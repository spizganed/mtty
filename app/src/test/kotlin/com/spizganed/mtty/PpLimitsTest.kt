package com.spizganed.mtty

import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.ui.kit.toolPhrase
import com.spizganed.mtty.ui.settings.PpLimits
import org.junit.Assert.assertEquals
import org.junit.Test

class PpLimitsTest {
    @Test fun theFileKeepsWhatTheUserPicked() {
        val l = PpLimits(anyScreen = true, allow = listOf("com.example.one"))
        val o = org.json.JSONObject(l.json()) // the names that limits.go reads
        assertEquals(listOf("any", "project", "com.example.one"), listOf(o.getString("screen"), o.getString("apps"), o.getJSONArray("allow").getString(0)))
        assertEquals(l, PpLimits.of(l.json()))
        for (bad in listOf(null, "", "{", "{}")) assertEquals(PpLimits(), PpLimits.of(bad))
    }

    @Test fun aStepOfPpReadsAsAnAppTest() {
        fun words(c: String) = toolPhrase(ChatItem.Tool("1", "Bash", mapOf("command" to c), result = ""))
        for (c in listOf("pp run <<'EOF'\ntap \"A\"\nEOF", "cd app && PP_PKG=com.x.y pp tap \"Go\"", "pp display hidden --open")) assertEquals(c, "Tested an app", words(c))
        for (c in listOf("npm run app tap", "echo pp", "cat pp.go")) assertEquals(c, "Ran a command", words(c))
    }
}
