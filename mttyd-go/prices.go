package main

import (
	"math"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

// What the tokens of a chat cost at the public API prices. The list is the catalog of models.dev, so a new model has its price with no
// update of mtty. Dollars for a million tokens.

type apiPrice struct {
	In, Out, Read, Write float64
	// Over this many tokens in the prompt, the model has other prices (0: it has not).
	Over int64
	Big  *apiPrice
}

const pricesKept = 24 * time.Hour

var (
	pricesMu  sync.Mutex
	prices    map[string]apiPrice
	pricesAt  time.Time // of the list
	pricesTry time.Time // of the last download
)

// The makers first: a reseller can have another price for the same model.
var priceMakers = []string{"anthropic", "openai", "google", "xai", "deepseek", "moonshotai", "zai", "minimax", "mistral", "alibaba", "opencode", "openrouter"}

// loadPrices downloads the list. A test replaces it.
var loadPrices = func() map[string]apiPrice {
	type cost struct {
		Input      *float64
		Output     *float64
		CacheRead  *float64 `json:"cache_read"`
		CacheWrite *float64 `json:"cache_write"`
		Tiers      []struct {
			Input, Output float64
			CacheRead     *float64 `json:"cache_read"`
			CacheWrite    *float64 `json:"cache_write"`
			Tier          struct {
				Type string
				Size int64
			}
		}
	}
	var all map[string]struct {
		Models map[string]struct{ Cost *cost }
	}
	if !fetchModelJSON("https://models.dev/api.json", 15*time.Second, &all) {
		return nil
	}
	or := func(v *float64, other float64) float64 {
		if v == nil {
			return other
		}
		return *v
	}
	out := map[string]apiPrice{}
	for _, maker := range priceMakers {
		for id, m := range all[maker].Models {
			id = id[strings.LastIndex(id, "/")+1:]
			if _, known := out[id]; known || m.Cost == nil || m.Cost.Input == nil || m.Cost.Output == nil {
				continue
			}
			p := apiPrice{In: *m.Cost.Input, Out: *m.Cost.Output, Read: or(m.Cost.CacheRead, *m.Cost.Input), Write: or(m.Cost.CacheWrite, *m.Cost.Input)}
			if len(m.Cost.Tiers) == 1 && m.Cost.Tiers[0].Tier.Type == "context" {
				t := m.Cost.Tiers[0]
				p.Over, p.Big = t.Tier.Size, &apiPrice{In: t.Input, Out: t.Output, Read: or(t.CacheRead, t.Input), Write: or(t.CacheWrite, t.Input)}
			}
			out[id] = p
		}
	}
	return out
}

// freshPrices makes the list ready. Only the first download makes the caller wait: later an old list serves until the new one is
// there. The caller holds scanMu.
func (h *Hub) freshPrices() {
	pricesMu.Lock()
	file := filepath.Join(h.cacheDir, "prices.json")
	if prices == nil {
		var saved struct {
			At   int64
			List map[string]apiPrice
		}
		if ceReadJSON(file, &saved); len(saved.List) > 0 {
			prices, pricesAt = saved.List, time.UnixMilli(saved.At)
		}
	}
	first := prices == nil
	due := time.Since(pricesAt) >= pricesKept && time.Since(pricesTry) >= 10*time.Minute
	if due {
		pricesTry = time.Now()
	}
	pricesMu.Unlock()
	keep := func(list map[string]apiPrice) {
		if len(list) > 0 {
			now := time.Now()
			pricesMu.Lock()
			prices, pricesAt = list, now
			pricesMu.Unlock()
			_ = ceWriteJSONAtomic(file, Msg{"At": now.UnixMilli(), "List": list})
		}
	}
	if due && first {
		keep(loadPrices())
	} else if due {
		h.spawn("prices", func() {
			list := loadPrices()
			// Not in the middle of a count: it would save old costs under the new prices.
			scanMu.Lock()
			defer scanMu.Unlock()
			keep(list)
		})
	}
}

var (
	priceDate = regexp.MustCompile(`-20\d{6}$`)
	// The effort and the route that an agent adds to the name of a model.
	priceTail = regexp.MustCompile(`-(minimal|low|medium|high|xhigh|max|thinking|tiered)$`)
)

// priceOf finds the price of a model by the name that an agent gives it ("opus[1m]", "openai/gpt-5", "gemini-4-pro-high").
func priceOf(model string) (apiPrice, bool) {
	pricesMu.Lock()
	defer pricesMu.Unlock()
	id, _, _ := strings.Cut(model[strings.LastIndex(model, "/")+1:], "[")
	id, _, _ = strings.Cut(id, ":")
	for {
		if p, ok := prices[id]; ok {
			return p, true
		}
		if s := priceDate.ReplaceAllString(id, ""); s != id {
			id = s
		} else if s := priceTail.ReplaceAllString(id, ""); s != id {
			id = s
		} else {
			return apiPrice{}, false
		}
	}
}

// priced fills in what one reply costs at API prices, and what the cache saved. A model with no public price counts as Unpriced.
func priced(model string, t usageTotals) usageTotals {
	p, ok := priceOf(model)
	if !ok {
		t.Unpriced = t.Input + t.Output + t.CacheWrite
		return t
	}
	// The size of the prompt is known for a single reply only.
	if p.Big != nil && t.Turns <= 1 && t.Input+t.CacheRead+t.CacheWrite > p.Over {
		p = *p.Big
	}
	// A cache of one hour costs twice the input to write, one of 5 minutes the listed price.
	hour := min(t.write1h, t.CacheWrite)
	t.API = (float64(t.Input)*p.In + float64(t.Output)*p.Out + float64(t.CacheRead)*p.Read + float64(t.CacheWrite-hour)*p.Write + float64(hour)*2*p.In) / 1e6
	t.Saved = math.Max(0, float64(t.CacheRead)*(p.In-p.Read)/1e6)
	return t
}
