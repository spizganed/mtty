package com.spizganed.mtty

import com.spizganed.mtty.daemon.AgentAccount
import com.spizganed.mtty.daemon.pickableAccounts
import com.spizganed.mtty.daemon.switchTargets
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentAccountsTest {
    private fun a(id: String, active: Boolean = false, signedIn: Boolean? = true, service: String = "") = AgentAccount(id, id, signedIn, active, service)

    @Test fun switchSkipsTheOneInUseTheSignedOutAndTheEnvironment() {
        val list = listOf(a("main", active = true), a("b"), a("out", signedIn = false), a("unknown", signedIn = null), a(""))
        assertEquals(listOf("b", "unknown"), switchTargets(list).map { it.id })
    }

    @Test fun onlyAServiceWithTwoAccountsHasAPick() {
        val list = listOf(a("go1", active = true, service = "go"), a("go2", service = "go"), a("zen", active = true, service = "zen"), a("", service = "zen"))
        assertEquals(listOf("go1", "go2"), pickableAccounts(list).map { it.id })
    }
}
