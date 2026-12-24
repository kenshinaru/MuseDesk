package app.musedesk.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bentuk chat persis seperti yang direkam dari server asli (24 Des 2026), tanpa isi aslinya. */
class StreamProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    @Test fun sendBodyMatchesWhatTheServerAccepted() {
        val main = ChatStream.send("halo \"kamu\"", null, "n-1")
        assertEquals("""[{"type":"text","text":"halo \"kamu\""}]""", main["items"].toString())
        assertEquals("n-1", main.str("node_id"))
        assertNull("obrolan utama tanpa session_id", main["session_id"])
        assertEquals("S-1", ChatStream.send("x", "S-1", "n").str("session_id"))
        assertEquals("tetap per akun", ChatStream.node("a"), ChatStream.node("a"))
        assertFalse(ChatStream.node("a") == ChatStream.node("b"))
        assertEquals("7", ChatStream.subscribe(null, 7).str("after_chat_event_seq"))
    }

    private fun TurnReader.feed(vararg lines: String) = lines.forEach { accept(json.parseToJsonElement(it) as JsonObject) }
    private fun ev(name: String, payload: String, session: String = "s") =
        """{"type":"event","event":"$name","payload":{"session_id":"$session",$payload}}"""
    private fun done(seq: Int, text: String) = ev("delta.message_done",
        """"message_seq":$seq,"status":"completed","transcript":{"messages":[{"content":[{"type":"text","text":"$text"}]}]}""")
    private val hello = """{"type":"res","status":"ok","payload":{"session_id":"s","is_primary":true}}"""

    @Test fun oneTurnMayHoldSeveralMessages() {
        val turn = TurnReader(10, "u")
        turn.feed(hello, ev("task.status", """"status":"running""""), ev("message.user", """"message_id":"u","seq":11"""),
            ev("delta.message_start", """"message_seq":12"""), ev("delta.text_append", """"message_seq":12,"text":"aku """"),
            ev("delta.text_append", """"message_seq":12,"text":"cek""""))
        assertEquals("aku cek", turn.text)
        turn.feed(done(12, "aku cek ya"))
        assertFalse("masih memakai alat", turn.done)
        turn.feed(done(13, "jam 3"), ev("task.status", """"status":"completed""""))
        assertTrue(turn.done)
        assertEquals(listOf("aku cek ya", "jam 3"), turn.messages)
        assertEquals("jam 3", turn.text)
    }

    @Test fun ignoresOldRepliesOtherChatsAndEarlierTasks() {
        val turn = TurnReader(10, "u")
        // Server mengulang balasan lama setiap kali berlangganan.
        turn.feed(hello, done(9, "lama"), ev("message.user", """"message_id":"lain","seq":10"""), ev("task.status", """"status":"completed""""))
        assertNull(turn.text); assertFalse(turn.done)
        turn.feed(ev("message.user", """"message_id":"u","seq":12"""), done(11, "jawaban pesan sebelumnya"),
            ev("task.status", """"status":"completed""""), ev("delta.message_done", """"message_seq":20,"status":"completed"""", "lain"))
        assertNull(turn.text); assertFalse("tugas sebelumnya yang selesai", turn.done)
        turn.feed(done(13, "ini"), ev("agent.status", """"activity_code":"online""""))
        assertTrue(turn.resting); assertFalse(turn.done)
    }

    /** Balasan kilat di obrolan baru: selesai sebelum sempat didengarkan, jadi semuanya siaran ulang. */
    @Test fun replayedTurnSettlesAndNeverDoublesItsText() {
        val turn = TurnReader(0, "u")
        turn.feed(hello, ev("task.status", """"status":"completed""""), ev("message.user", """"message_id":"u","seq":1"""), done(2, "siap"),
            ev("delta.text_append", """"message_seq":2,"text":"siap""""))
        assertEquals("siap", turn.text)
        assertTrue(turn.resting)
        turn.feed(ev("task.status", """"status":"running""""))
        assertFalse(turn.resting)
    }

    /** Terekam di server asli: keadaan "sudah diam" datang duluan, potongan teksnya menyusul. */
    @Test fun replayedPiecesAfterTheIdleSignalStillSettle() {
        val turn = TurnReader(0, "u")
        turn.feed(hello, ev("agent.status", """"activity_code":"online""""), ev("message.user", """"message_id":"u","seq":1"""),
            ev("delta.message_start", """"message_seq":2"""), ev("delta.text_append", """"message_seq":2,"text":"siap""""))
        assertFalse("masih ditulis", turn.resting)
        turn.feed(done(2, "siap"))
        assertTrue(turn.resting)
        turn.feed(ev("agent.status", """"activity_code":"working""""))
        assertFalse("lanjut memakai alat", turn.resting)
    }

    @Test fun failedTaskWithoutTextStillEnds() {
        val turn = TurnReader(0, "u")
        turn.feed(hello, ev("message.user", """"message_id":"u","seq":1"""), ev("task.status", """"status":"running""""), ev("task.status", """"status":"failed""""))
        assertTrue(turn.done); assertNull(turn.text)
    }

    @Test fun parsesSessionListAndCursor() {
        val page = SessionList.parse(json.parseToJsonElement("""
            {"sessions":[
              {"session_id":"s1","title":"Kerjaan","updated_at_ms":"1700000000000","is_primary":true,
               "unread_count":2,"pinned":true},
              {"session_id":"s2","snippet":"halo dunia","is_thread":true,"archived":false}
            ],"next_cursor":"CUR9"}"""))!!
        assertEquals(2, page.sessions.size)
        assertEquals("CUR9", page.nextCursor)
        val s1 = page.sessions[0]
        assertEquals("s1", s1.id)
        assertEquals("Kerjaan", s1.title)
        assertTrue(s1.isPrimary && s1.pinned)
        assertEquals(2, s1.unread)
        assertEquals(1700000000000L, s1.updatedAt)
        // kolom title kosong -> ambil snippet
        assertEquals("halo dunia", page.sessions[1].title)
    }

    @Test fun sessionListUnwrapsResultAndRejectsJunk() {
        val wrapped = SessionList.parse(json.parseToJsonElement(
            """{"result":{"sessions":[{"session_id":"x"}],"next_cursor":null}}"""))!!
        assertEquals(1, wrapped.sessions.size)
        assertNull(wrapped.nextCursor)
        assertNull(SessionList.parse(json.parseToJsonElement("""{"foo":1}""")))
        assertNull(SessionList.parse(json.parseToJsonElement("""[]""")))
    }
}
