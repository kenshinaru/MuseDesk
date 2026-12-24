package app.musedesk.chat

import app.musedesk.approver.FakeCookie
import app.musedesk.approver.MuseGateway
import app.musedesk.data.MediaItem
import app.musedesk.web.ChatMessage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    @Volatile private var door: Int? = null
    @Volatile private var wakes = 0
    private val muse = FakeMuse(server, { wakes++; if (wakes >= 2) door = null; 200 }) { door }
    private val gateway get() = MuseGateway(server.url("/"), server.url("/v1/noise"), wakePauseMs = 5)
    private val lines = object : AccountLines {
        override suspend fun <T : Any> borrow(accountId: String, block: suspend (MuseGateway.Connection) -> T): T? = null
        override suspend fun cookie(accountId: String) = FakeCookie("sesi-uji-0123456789")
    }
    private val lane by lazy { MuseLane(gateway, lines, pollMs = 30, restMs = 100) }
    private fun outgoing(name: String, mime: String, text: String) =
        Outgoing(folder.newFile(name).apply { writeText(text) }, name, mime)

    @After fun tearDown() = server.shutdown()

    /** Rekaman server asli: empat lampiran satu balasan memakai message_id yang sama. */
    @Test fun readsEveryAttachmentFromARealHistory() {
        val raw = javaClass.getResource("/history-media.json")!!.readText()
        val rows = ChatEvents.parse(Json.parseToJsonElement(raw))!!.messages
        val asked = rows.first()
        assertEquals("Tes aplikasi. Jawab singkat: apa kata/kode di tiap lampiran (PDF, teks, video)?", asked.text)
        assertEquals(listOf("dok.pdf" to "file", "catatan.txt" to "file", "video.mp4" to "video"), asked.files.map { it.name to it.kind })
        val replies = rows.takeLast(4)
        assertTrue(replies.all { it.role == "assistant" && it.text.isEmpty() && it.files.size == 1 })
        assertEquals(listOf("image", "video", "file", "audio"), replies.map { it.files[0].kind })
        assertEquals("workspace/uji-lampiran/biru.png", replies[0].files[0].path)
        assertEquals("nada.mp3", replies[3].files[0].name)
    }

    @Test fun neverReadsOutsideTheWorkspace() {
        for (bad in listOf("", "/etc/passwd", "sandbox://workspace/../rahasia", "workspace//x", "https://contoh/x", "workspace"))
            assertEquals(bad, "", MediaItem.cleanPath(bad))
        assertEquals("workspace/a b.png", MediaItem.cleanPath("sandbox://workspace/a b.png"))
        assertEquals("workspace/a%20b%3F.png", MediaItem.encoded("workspace/a b?.png"))
        assertEquals("a_b.png", MediaItem.safeName("../x/a?b.png")); assertEquals("file", MediaItem.safeName("..."))
    }

    @Test fun smallFilesRideAlongAndTheReplyBringsItsOwn() = runBlocking {
        muse.shows = listOf(""""kind":"image","id":"p1","data":{"images":[{"path":"sandbox://workspace/hasil.png","mime":"image/png","byte_len":7}]}""")
        val out = lane.ask("a", "baru", "lihat ini", 5_000, fresh = true, files = listOf(outgoing("f.jpg", "image/jpeg", "foto"))) as Outcome.Replied
        assertTrue(out.finished)
        assertEquals(listOf(MediaItem("image", "hasil.png", "image/png", "workspace/hasil.png", 7)), out.files)
        assertEquals("foto", muse.store["workspace/user/files/f.jpg"])
        assertTrue(muse.gateway.calls.none { it.path == ChatStream.WRITE })
    }

    @Test fun mediaWithoutWordsIsStillAnAnswer() = runBlocking {
        muse.reply = { emptyList() }
        muse.shows = listOf(""""kind":"file","id":"p","data":{"file":{"path":"sandbox://workspace/x.pdf","mime":"application/pdf"}}""")
        val out = lane.ask("a", null, "", 5_000, files = listOf(outgoing("f.txt", "text/plain", "isi"))) as Outcome.Replied
        assertEquals(null, out.text); assertEquals("x.pdf", out.files.single().name)
    }

    @Test fun bigFilesGoUpInPartsAndComeBackWhole() = runBlocking {
        val text = "0123456789abcdef".repeat(90_000) // 1,44 MB
        val parts = mutableListOf<Float>()
        val out = lane.ask("a", null, "besar", 8_000, watcher = object : TurnWatcher() { override fun uploading(part: Float) { parts += part } },
            files = listOf(outgoing("besar & panjang.txt", "text/plain", text)))
        assertTrue(out.toString(), out is Outcome.Replied)
        assertEquals(3, muse.gateway.calls.count { it.path == ChatStream.WRITE })
        assertEquals(1f, parts.last())
        val (path, stored) = muse.store.entries.single().toPair()
        assertEquals(text, stored); assertTrue(path, path.startsWith("workspace/user/files/besar _ panjang_"))

        val library = MediaLibrary(gateway, lines, folder.newFolder("media"), part = 400_000)
        val item = MediaItem("file", "besar.txt", "text/plain", path, text.length.toLong())
        val file = library.file("a", item)
        assertEquals(text, file.readText())
        val before = muse.gateway.calls.size
        assertEquals("sudah ada di HP", file, library.file("a", item)); assertEquals(before, muse.gateway.calls.size)
        val gone = runCatching { library.file("a", item.copy(path = "workspace/hilang.txt")) }.exceptionOrNull()
        assertTrue("$gone", gone is MediaGone)
        library.forget("a"); assertFalse(file.exists())
    }

    /** VM yang lama tidak dipakai menjawab 502 sampai dibangunkan. */
    @Test fun wakesASleepingVmThenSends() = runBlocking {
        door = 502
        assertEquals(Outcome.Replied("balasan: halo", true), lane.ask("a", null, "halo", 5_000))
        assertEquals(2, wakes); assertEquals(listOf("halo"), muse.users())
    }

    @Test fun backgroundWorkLeavesASleepingVmAlone() = runBlocking {
        door = 502
        assertTrue(runCatching { lane.profile("a", "", wake = false) }.isFailure)
        assertEquals(0, wakes)
    }

    @Test fun profileGivesTheNameAndOnlyFetchesANewAvatar() = runBlocking {
        muse.identity = """{"name":"Luna","name_set":true,"path":"IDENTITY.md","avatar":{"image_exists":true,"image_path":"assets/avatar/reference/hatch.jpg","assets_revision":"r1"}}"""
        val first = lane.profile("a", "", wake = false)
        assertEquals("Luna", first.name); assertTrue(first.named)
        assertEquals("gambar kecil", String(first.picture!!))
        assertEquals(null, lane.profile("a", first.avatarMark, wake = false).picture)
        assertEquals(1, muse.gateway.calls.count { it.path.startsWith("/fs/thumbnail/") })
    }

    @Test fun deletedSideChatIsReportedAsGone() = runBlocking {
        val out = lane.ask("a", "terhapus", "halo", 5_000) as Outcome.NotSent
        assertTrue(out.gone); assertTrue(muse.users().isEmpty())
        assertTrue(lane.rename("a", "s", "Grup: Tes")); assertEquals("Grup: Tes", muse.titles["s"])
    }

    @Test fun serverHistoryWinsOnceThereAreAttachments() {
        val photo = MediaItem("image", "biru.png", "image/png", "workspace/biru.png")
        val history = listOf(ChatMessage("user", "minta gambar"), ChatMessage("assistant", "ini dia"), ChatMessage("assistant", "", 1, listOf(photo)))
        val page = listOf(ChatMessage("user", "minta gambar"), ChatMessage("assistant", "ini dia"), ChatMessage("assistant", "", 1))
        assertEquals(history, withMedia(history, page))
        val newer = ChatMessage("user", "makasih")
        assertEquals("yang lebih baru dari halaman tetap ikut", history + newer, withMedia(history, page + newer))
        assertEquals("tanpa lampiran, aturan lama", page, withMedia(history.take(2), page))
    }
}
