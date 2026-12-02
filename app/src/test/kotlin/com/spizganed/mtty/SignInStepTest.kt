package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Test

/** The steps of the mttyd sign-in window become the steps of the sign-in sheet. */
class SignInStepTest {
    private fun login(kind: String, url: String? = null, code: String? = null, input: String? = null) = AgentLogin("grok", kind, url, code, "x", input, "T", listOf("a", "b"), 0, true)

    @Test fun eachKindHasItsStep() {
        assertEquals(null, signInStepOf(null, false))
        assertEquals(SignInStep.Link("https://p", "AB-12", null), signInStepOf(login("link", "https://p", "AB-12"), false))
        assertEquals(SignInStep.Link("https://p", null, "Code from the page, if it shows one"), signInStepOf(login("link", "https://p", input = "code"), false))
        assertEquals(SignInStep.Starting, signInStepOf(login("link"), false))
        assertEquals(SignInStep.Choice("T", listOf("a", "b")), signInStepOf(login("choice"), false))
        assertEquals(SignInStep.Text("T", true), signInStepOf(login("text"), false))
        assertEquals(SignInStep.Done(true, "x"), signInStepOf(login("done"), true))
        // Hermes: a prompt with a default takes an empty answer; the end names the model and provider that Hermes uses now.
        val base = AgentLogin("hermes", "text", null, null, null, title = "Base URL [https://api.deepseek.com/v1]", optional = true)
        assertEquals(SignInStep.Text("Base URL [https://api.deepseek.com/v1]", false, optional = true), signInStepOf(base, false))
        assertEquals(SignInStep.Done(false, "Hermes uses deepseek-flash through DeepSeek"), signInStepOf(base.copy(kind = "done", text = "Hermes uses deepseek-flash through DeepSeek"), false))
        assertEquals(SignInStep.Done(false, null), signInStepOf(base.copy(kind = "done", text = "Signed in"), false))
        assertEquals(SignInStep.Failed("x"), signInStepOf(login("error"), false))
        assertEquals(SignInStep.Starting, signInStepOf(login("wait"), false))
    }
}
