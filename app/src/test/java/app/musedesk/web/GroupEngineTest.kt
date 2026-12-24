package app.musedesk.web

import app.musedesk.data.Account
import app.musedesk.data.ChatGroup
import app.musedesk.data.GroupMessage
import app.musedesk.data.GroupSeat
import app.musedesk.data.MediaItem
import app.musedesk.web.GroupEngine.Answer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupEngineTest {
    private val members = listOf(Account(id = "a", name = "Satu"), Account(id = "b", name = "Dua"))

    @Test fun everyoneIsAskedAtOnceAndAnswersAsTheyFinish() = runBlocking {
        val bothIn = CompletableDeferred<Unit>()
        var inside = 0
        val order = mutableListOf<String>()
        val out = withTimeout(3_000) {
            GroupEngine { account, _, phase ->
                phase(GroupPhase.SENDING)
                if (++inside == 2) bothIn.complete(Unit)
                bothIn.await() // macet selamanya kalau dikirim bergiliran
                if (account.id == "a") delay(80)
                Answer("dari ${account.id}")
            }.round(members, onReply = { order += it.accountId })
        }
        assertEquals("yang cepat tampil duluan", listOf("b", "a"), order)
        assertEquals(listOf("dari a", "dari b"), out.map { it.text })
    }

    @Test fun resendsOnceOnlyWhenItSurelyDidNotArrive() = runBlocking {
        val asked = mutableListOf<Pair<String, Boolean>>()
        val phases = mutableListOf<Pair<String, GroupPhase>>()
        val out = GroupEngine(1) { account, last, _ ->
            asked += account.id to last
            if (account.id == "a") (if (last) Answer("jadi") else Answer(null, resend = true)) else Answer(null, "mungkin sampai")
        }.round(members, onPhase = { id, phase -> phases += id to phase })
        assertEquals(listOf("a" to false, "a" to true), asked.filter { it.first == "a" })
        assertEquals("yang meragukan tidak dikirim ulang", listOf("b" to false), asked.filter { it.first == "b" })
        assertEquals("jadi", out[0].text)
        assertEquals("mungkin sampai", out[1].error)
        assertEquals(listOf(GroupPhase.CONNECTING, GroupPhase.RETRYING, GroupPhase.DONE), phases.filter { it.first == "a" }.map { it.second })
        assertEquals(GroupPhase.FAILED, phases.last { it.first == "b" }.second)
    }

    @Test fun oneBrokenAccountDoesNotStopTheOthers() = runBlocking {
        val out = GroupEngine { account, _, _ -> if (account.id == "a") error("rusak") else Answer("aman") }.round(members)
        assertEquals(listOf(null, "aman"), out.map { it.text })
        assertEquals("gagal mengirim", out[0].error)
    }

    @Test fun mediaAloneIsAnAnswerAndOwnNameIsNotRepeated() = runBlocking {
        val photo = MediaItem(MediaItem.IMAGE, "a.png", "image/png", "workspace/a.png")
        val out = GroupEngine { account, _, _ ->
            if (account.id == "a") Answer(null, "belum selesai", files = listOf(photo)) else Answer("**Dua:** halo")
        }.round(members)
        assertEquals(listOf(photo), out[0].files); assertEquals(null, out[0].error)
        assertEquals("halo", out[1].text)
    }

    private val names = mapOf("a" to "Satu", "b" to "Dua")
    private fun say(group: ChatGroup, message: GroupMessage, me: String) = GroupTalk.compose(group, message, me, names, true)

    @Test fun framingIsSentOnceThenOnlyTheTranscript() {
        val first = GroupMessage("u1", "user", text = "halo semua")
        var group = ChatGroup("g", "Tes", listOf("a", "b"), listOf(first))
        val opening = say(group, first, "a")
        assertTrue(opening, "grup \"Tes\"" in opening && "sebagai \"Satu\"" in opening && "Dua" in opening)
        assertTrue(opening.endsWith("\n\nUser: halo semua"))

        val second = GroupMessage("u2", "user", text = "lanjut")
        group = group.copy(seats = mapOf("a" to GroupSeat("s", "u1"), "b" to GroupSeat("t", "u1")), messages = listOf(
            first, GroupMessage("r1", "a", "Satu", "hai dari satu"), GroupMessage("r2", "b", "Dua", "hai\ndari dua",
                files = listOf(MediaItem(name = "x.pdf"))), GroupMessage("e", "b", "Dua", "belum login", failed = true), second))
        assertEquals("Dua: hai\ndari dua [mengirim x.pdf]\nUser: lanjut", say(group, second, "a"))
        assertEquals("Satu: hai dari satu\nUser: lanjut", say(group, second, "b"))
    }

    @Test fun queuedMessagesWaitForTheirOwnTurnAndMissedOnesCatchUp() {
        val u1 = GroupMessage("u1", "user", text = "satu"); val u2 = GroupMessage("u2", "user", text = "dua"); val u3 = GroupMessage("u3", "user", text = "tiga")
        val group = ChatGroup("g", "Tes", listOf("a", "b"), listOf(u1, u2, u3), seats = mapOf("a" to GroupSeat("s", "u1"), "b" to GroupSeat("t", "u2")))
        assertEquals("User: dua", say(group, u2, "a"))
        assertEquals("pesan yang gagal sampai ikut menyusul", "User: dua\nUser: tiga", say(group, u3, "a"))
        assertEquals("User: tiga", say(group, u3, "b"))
    }
}
