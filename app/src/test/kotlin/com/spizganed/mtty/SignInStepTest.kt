package com.spizganed.mtty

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
        assertEquals(SignInStep.Done(true), signInStepOf(login("done"), true))
        assertEquals(SignInStep.Failed("x"), signInStepOf(login("error"), false))
        assertEquals(SignInStep.Starting, signInStepOf(login("wait"), false))
    }
}
