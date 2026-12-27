package pp

import (
	"errors"
	"fmt"
	"io"
	"os"
	"strings"
	"time"
)

const runSteps = " open launch back texts nodes dump ui tap hold xy tapxy wait go type key shot swipe scroll fling find front audit expect sleep perf log compare "

// split cuts a line into words with the quotes of a shell. A # at the start of a word begins a comment.
func split(line string) ([]string, error) {
	var words []string
	var word []rune
	in, quoted := false, rune(0)
	r := []rune(line)
	for i := 0; i < len(r); i++ {
		c := r[i]
		switch {
		case quoted != 0 && c == quoted:
			quoted = 0
		case quoted == '\'':
			word = append(word, c)
		case quoted == '"':
			if c == '\\' && i+1 < len(r) && (r[i+1] == '"' || r[i+1] == '\\') {
				i++
				c = r[i]
			}
			word = append(word, c)
		case c == '\'' || c == '"':
			quoted, in = c, true
		case c == '\\':
			if i++; i == len(r) {
				return nil, errors.New("No escaped character")
			}
			word, in = append(word, r[i]), true
		case c == ' ' || c == '\t' || c == '\r':
			if in {
				words = append(words, string(word))
			}
			word, in = nil, false
		case c == '#' && !in:
			i = len(r)
		default:
			word, in = append(word, c), true
		}
	}
	if quoted != 0 {
		return nil, errors.New("No closing quotation")
	}
	if in {
		words = append(words, string(word))
	}
	return words, nil
}

type runStep struct {
	line int
	text string
	soft bool
	args []string
}

// readSteps reads all lines before the first step runs: a typo must not leave half a run on the phone.
func readSteps(text string) ([]runStep, error) {
	var steps []runStep
	for i, l := range strings.Split(strings.TrimSuffix(text, "\n"), "\n") {
		l = strings.TrimSpace(l)
		args, err := split(l)
		if err != nil {
			return nil, fmt.Errorf("pp run: line %d: %w: %s", i+1, err, l)
		}
		if len(args) > 0 && args[0] == "pp" {
			args = args[1:]
		}
		if len(args) == 0 {
			continue
		}
		s := runStep{line: i + 1, text: l, args: args}
		if args[0] == "try" && len(args) > 1 {
			s.soft, s.args = true, args[1:]
		}
		if !strings.Contains(runSteps, " "+s.args[0]+" ") {
			return nil, fmt.Errorf("pp run: line %d: %s is not a step of a run: %s", i+1, s.args[0], l)
		}
		steps = append(steps, s)
	}
	if steps == nil {
		return nil, errors.New("pp run: no steps: give them on stdin or in a file")
	}
	return steps, nil
}

func (a *app) run(file string) {
	in := a.in
	if file != "" {
		f, err := os.Open(file)
		if err != nil {
			usage("no file: " + file)
		}
		defer f.Close()
		in = f
	}
	text, err := io.ReadAll(in)
	if err != nil {
		usage(err.Error())
	}
	steps, err := readSteps(string(text))
	if err != nil {
		panic(fail{1, err.Error()})
	}
	for i, s := range steps {
		a.quiet, a.soft = i < len(steps)-1, s.soft
		code := 0
		switch s.args[0] {
		case "sleep":
			code = a.try(func() { time.Sleep(time.Duration(millis(at(s.args, 1), 1)) * time.Millisecond) })
		case "expect":
			code = a.step([]string{"wait", at(s.args, 1), "0"})
		default:
			code = a.step(s.args)
		}
		if code == 0 {
			continue
		}
		if s.soft {
			fmt.Fprintf(a.err, "pp run: line %d failed, going on: %s\n", s.line, s.text)
			continue
		}
		panic(fail{code, fmt.Sprintf("pp run: stopped at line %d (exit %d): %s", s.line, code, s.text)})
	}
	fmt.Fprintf(a.stdout, "pp run: %d steps ok\n", len(steps))
}
