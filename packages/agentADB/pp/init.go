package pp

import (
	"fmt"
	"io"
	"os"
	"regexp"
	"strings"
)

const (
	docBegin = "<!-- agentADB: begin -->"
	docEnd   = "<!-- agentADB: end -->"
	docBlock = docBegin + "\n" +
		"Android apps on the phone: use `pp` (agentADB) to open, tap, type, read and picture them, not plain adb. `pp help` when you need it.\n" +
		docEnd + "\n"
)

var docRe = regexp.MustCompile("(?s)" + regexp.QuoteMeta(docBegin) + ".*?" + regexp.QuoteMeta(docEnd) + `\n?`)

func docWith(text string) string {
	if docRe.MatchString(text) {
		return docRe.ReplaceAllLiteralString(text, docBlock)
	}
	if text = strings.TrimRight(text, "\n"); text != "" {
		text += "\n\n"
	}
	return text + docBlock
}

// initDocs writes the pp block into AGENTS.md and CLAUDE.md of this folder.
func initDocs(out io.Writer) {
	for _, name := range []string{"AGENTS.md", "CLAUDE.md"} {
		text, err := os.ReadFile(name)
		if err == nil || os.IsNotExist(err) {
			err = os.WriteFile(name, []byte(docWith(string(text))), 0o644)
		}
		if err != nil {
			usage(err.Error())
		}
		fmt.Fprintln(out, "wrote", name)
	}
}
