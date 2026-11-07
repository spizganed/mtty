package com.spizganed.meowtty.term

import org.junit.Assume.assumeTrue
import org.junit.Before

/** The tests of [CoreTest] on [GhosttyTerminal]. They run only where the host library exists: `tools/libghostty/build.sh host`. */
class GhosttyTerminalTest : CoreTest() {
    @Before fun library() = assumeTrue("libmeowtty-vt-host.so is missing", GhosttyTerminal.available)

    override fun newCore(columns: Int, rows: Int, history: Int, host: TerminalHost): TermCore = GhosttyTerminal(columns, rows, history, host)
}
