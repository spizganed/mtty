package com.spizganed.mtty

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the wake lock of [LinkService] holds for the agents. */
class AgentsNeedCpuTest {
    @Test fun aLinkThatStaysDownLetsThePhoneSleepAndAScheduleWakesItAgain() = runBlocking {
        val up = MutableStateFlow(false)
        val busy = MutableStateFlow(true)
        var need: Boolean? = null
        val job = launch { agentsNeedCpu(up, busy, 300).collect { need = it } }
        delay(100); assertEquals("mttyd starts", true, need)
        delay(500); assertEquals("mttyd never came", false, need)
        busy.value = true // the alarm of a schedule
        delay(100); assertEquals("the schedule", true, need)
        delay(500); assertEquals("the schedule, with no mttyd", false, need)
        up.value = true
        delay(50); busy.value = true
        delay(500); assertEquals("an agent works for long", true, need)
        up.value = false // mttyd died while the agent worked
        delay(100); assertEquals("the link is down", true, need)
        delay(500); assertEquals("mttyd died", false, need)
        up.value = true
        delay(50); assertEquals("nothing works", false, need)
        job.cancel()
    }
}
