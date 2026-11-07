package com.spizganed.meowtty.term

import org.junit.Assert.assertTrue
import org.junit.Test

/** The tests of [CoreTest] on [Terminal]. */
class TerminalTest : CoreTest() {
    override fun newCore(columns: Int, rows: Int, history: Int, host: TerminalHost): TermCore = Terminal(columns, rows, history, host)

    /** Another id parameter is another link, even with the same URI. libghostty-vt gives only the URI, so [GhosttyTerminal] cannot tell them apart. */
    @Test fun osc8IdParameter() {
        val t = term(20, 2).put("a\u001b]8;;https://x.dev/1\u0007link\u001b]8;;\u0007b\u001b]8;id=7;https://x.dev/1\u001b\\c")
        val id = t.row(0).linkAt(1)
        assertTrue(t.row(0).linkAt(6) != 0 && t.row(0).linkAt(6) != id)
    }
}
