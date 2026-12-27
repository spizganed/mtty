package main

import (
	"math"
	"testing"
)

// No test downloads the price list.
func init() { loadPrices = func() map[string]apiPrice { return testPrices } }

var testPrices = map[string]apiPrice{
	"claude-opus-5-6":  {In: 4, Out: 20, Read: 0.2, Write: 5},
	"claude-haiku-5-5": {In: 0.1, Out: 0.5, Read: 0.01, Write: 0.125, Over: 100_000, Big: &apiPrice{In: 0.5, Out: 2.5, Read: 0.05, Write: 0.625}},
	"gemini-4-pro":     {In: 2, Out: 12, Read: 0.2, Write: 2},
}

func TestPrices(t *testing.T) {
	h := &Hub{cacheDir: t.TempDir()}
	pricesMu.Lock()
	prices = testPrices
	pricesMu.Unlock()
	h.freshPrices()
	near := func(what string, got, want float64) {
		t.Helper()
		if math.Abs(got-want) > 1e-9 {
			t.Errorf("%s: %v, want %v", what, got, want)
		}
	}
	const m = 1_000_000
	u := priced("claude-opus-5-6[1m]", usageTotals{Input: m, Output: m, CacheRead: m, CacheWrite: 2 * m, write1h: m})
	near("opus", u.API, 4+20+0.2+5+8)
	near("saved", u.Saved, 3.8)
	near("small prompt", priced("claude-haiku-5-5", usageTotals{Input: 50_000}).API, 0.005)
	near("big prompt", priced("claude-haiku-5-5-20261001", usageTotals{Input: 200_000}).API, 0.1)
	near("effort in the name", priced("google/gemini-4-pro-tiered-high", usageTotals{Output: m}).API, 12)
	if u := priced("my-own-model", usageTotals{Input: 5, Output: 6}); u.API != 0 || u.Unpriced != 11 {
		t.Errorf("unknown: %+v", u)
	}
}
