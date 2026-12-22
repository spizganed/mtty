package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * The chat list crashes when two rows have one key (LazyColumn). Random orders of the mttyd messages (queue, chat, reset, sent,
 * send-failed), new bubbles, chat switches, Take Back and Stop must keep every row key unique. The release app of 2026-11-24
 * crashed with "pending-q-q25" (user report, 2026-11-25): the code before b94890c fails this test in less than 1 s.
 */
class MttydKeysFuzzTest {
    @Test fun keysStayUnique() {
        for (seed in 0 until 30000) {
            val r = Random(seed)
            val link = Mttyd("ws://127.0.0.1:1")
            link.wanted.value = "s"
            val log = mutableListOf<String>()
            val texts = listOf("a", "b")
            var cids = 0
            repeat(24) {
                val m: JSONObject = when (r.nextInt(9)) {
                    0, 1 -> {
                        val n = r.nextInt(3)
                        JSONObject().put("t", "queue").put("session", link.wanted.value).put("list", JSONArray((0 until 4).shuffled(r).take(n).map { i ->
                            JSONObject().put("id", "q$i").put("text", texts[r.nextInt(2)]).apply { if (r.nextBoolean() && cids > 0) put("cid", "c${r.nextInt(cids)}") }
                        }))
                    }
                    2, 3 -> JSONObject().put("t", "chat").apply { if (r.nextInt(3) == 0) put("reset", true) }.put("items", JSONArray((0 until r.nextInt(3)).map {
                        JSONObject().put("id", "u${r.nextInt(5)}").put("kind", "user").put("text", texts[r.nextInt(2)])
                    }))
                    6 -> JSONObject().put("t", if (r.nextBoolean()) "sent" else "send-failed").put("cid", "c${r.nextInt(cids + 1)}").put("error", "x")
                    7 -> { link.queue.value.randomOrNull(r)?.let { log += "takeBack ${it.id}"; link.takeBack(it) }; null }
                    8 -> { val t = texts[r.nextInt(2)]; log += "restore $t"; link.restore(t); null }
                    5 -> { val to = listOf("s", "t")[r.nextInt(2)]; link.attach(to); log += "attach $to"; null }
                    else -> {
                        val cid = "c${cids++}"
                        link.chat.value = link.chat.value + ChatItem.User("$PENDING$cid", texts[r.nextInt(2)], 1, cid = cid, send = Send.Sent)
                        log += "bubble $cid ${link.chat.value.last().let { (it as ChatItem.User).text }}"
                        null
                    }
                } ?: return@repeat
                log += m.toString()
                link.handle(m)
                val keys = link.chat.value.map { it.key }
                if (keys.size != keys.toSet().size) fail("seed $seed\n" + log.joinToString("\n") + "\n=> " + link.chat.value.joinToString("\n") )
            }
        }
    }
}
