package main

import (
	"os"

	"github.com/spizganed/agentADB/pp"
)

func main() { os.Exit(pp.Main(os.Args[1:])) }
