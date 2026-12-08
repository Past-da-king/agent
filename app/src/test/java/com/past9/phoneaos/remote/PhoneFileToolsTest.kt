package com.past9.phoneaos.remote

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.tools.PhoneFileOps
import com.past9.phoneaos.tools.PhoneFilesOrganiseTool
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Agents on his server or PC reach files on his phone (8 Dec 2026): a file sent TO the phone arrives as the desktop's
 * file relay sends it, a file can be taken FROM the phone, and folders can be organised, with a card before any delete.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneFileToolsTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var root: File
    private lateinit var db: AppDb
    private lateinit var session: RemoteSession

    private class Ctx(private val answer: String?) : ToolContext {
        override val agentLabel = "linked computer"
        val asked = mutableListOf<String>()
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asked += question; return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        root = File(app.cacheDir, "storage-${System.nanoTime()}").apply { mkdirs() }
        File(root, "Download").mkdirs(); File(root, "DCIM/Camera").mkdirs(); File(root, "Android/data/x").mkdirs()
        File(root, "Download/cv.pdf").writeText("my cv")
        File(root, "DCIM/Camera/IMG_1.jpg").writeText("jpeg bytes")
        db = AppDb.inMemory(app)
        session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
    }

    @After fun tearDown() { session.close(); root.deleteRecursively() }

    private fun organise(answer: String? = null, access: String? = null) = PhoneFilesOrganiseTool(app, { root }, { access })
    private fun run(input: JSONObject, ctx: ToolContext = Ctx(null), access: String? = null) = runBlocking { organise(access = access).run(input, ctx) }

    // ---- organising folders ----

    @Test fun anAgentMakesAFolderAndMovesAFileIntoIt() {
        assertTrue(run(JSONObject().put("action", "mkdir").put("path", "Documents/Taxes")).contains("Made the folder Documents/Taxes"))
        val said = run(JSONObject().put("action", "move").put("path", "Download/cv.pdf").put("to", "Documents/Taxes"))
        assertEquals("Moved Download/cv.pdf to Documents/Taxes/cv.pdf.", said)
        assertTrue(File(root, "Documents/Taxes/cv.pdf").isFile)
        assertFalse(File(root, "Download/cv.pdf").exists())
    }

    @Test fun renameAndCopyNeverOverwrite() {
        assertEquals("Renamed Download/cv.pdf to CV 2026.pdf.", run(JSONObject().put("action", "rename").put("path", "Download/cv.pdf").put("name", "CV 2026.pdf")))
        assertTrue(run(JSONObject().put("action", "copy").put("path", "Download/CV 2026.pdf").put("to", "Download/copy.pdf")).startsWith("Copied"))
        val again = run(JSONObject().put("action", "copy").put("path", "Download/CV 2026.pdf").put("to", "Download/copy.pdf"))
        assertTrue(again, again.contains("already there"))
        assertEquals("my cv", File(root, "Download/copy.pdf").readText())
    }

    @Test fun deletingAsksHimFirstAndKeepMeansKeep() {
        val ctx = Ctx("Keep")
        val said = runBlocking { organise().run(JSONObject().put("action", "delete").put("path", "Download/cv.pdf"), ctx) }
        assertTrue(said, said.startsWith("Not deleted"))
        assertTrue("the card says what goes", ctx.asked.single().contains("Download/cv.pdf"))
        assertTrue(File(root, "Download/cv.pdf").exists())

        val nobody = runBlocking { organise().run(JSONObject().put("action", "delete").put("path", "Download/cv.pdf"), Ctx(null)) }
        assertTrue("no answer is a no", nobody.contains("nobody answered") && File(root, "Download/cv.pdf").exists())

        val yes = runBlocking { organise().run(JSONObject().put("action", "delete").put("path", "Download/cv.pdf"), Ctx("Delete")) }
        assertTrue(yes, yes.startsWith("Deleted"))
        assertFalse(File(root, "Download/cv.pdf").exists())
    }

    @Test fun aFolderWithThingsInItGoesOnlyWhenSaidSo() {
        val no = runBlocking { organise().run(JSONObject().put("action", "delete").put("path", "DCIM"), Ctx("Delete")) }
        assertTrue(no, no.contains("recursive") && File(root, "DCIM/Camera/IMG_1.jpg").exists())
        val yes = runBlocking { organise().run(JSONObject().put("action", "delete").put("path", "DCIM").put("recursive", true), Ctx("Delete")) }
        assertTrue(yes, yes.contains("1 file") && !File(root, "DCIM").exists())
    }

    @Test fun nothingOutsideThePhonesStorageOrInsideAppPrivateFolders() {
        assertTrue(run(JSONObject().put("action", "move").put("path", "../secret").put("to", "Download")).contains(".."))
        assertTrue(run(JSONObject().put("action", "mkdir").put("path", "/etc/agent")).contains("outside the phone's storage"))
        assertTrue(run(JSONObject().put("action", "mkdir").put("path", "Android/data/y")).contains("private"))
        val ops = PhoneFileOps(root)
        assertEquals("Download/cv.pdf", ops.shown(ops.resolve(File(root, "Download/cv.pdf").path)))
    }

    @Test fun withoutAllFilesAccessTheToolSaysWhatIsMissing() {
        val said = run(JSONObject().put("action", "mkdir").put("path", "X"), access = "The phone has no access to its files: switch on All files access")
        assertTrue(said.contains("All files access"))
        assertFalse(File(root, "X").exists())
    }

    // ---- taking a file from the phone ----

    @Test fun aSmallFileComesBackAttachedToWhicheverComputerAsked() = runBlocking {
        // The desktop's device-file contract: { type: "file", name, mime, size, data }, saved by the node that asked.
        val tool = PhoneFileGetTool(app, { session }, { root }, { null }) { _, _ -> error("a small file is not uploaded") }
        val said = tool.run(JSONObject().put("path", "Download/cv.pdf"), Ctx(null))
        val parts = DeviceTools.shaped("phone_file_get", said) as org.json.JSONArray
        assertTrue(parts.getJSONObject(0).getString("text").contains("Download/cv.pdf"))
        val file = parts.getJSONObject(1)
        assertEquals("file", file.getString("type")); assertEquals("cv.pdf", file.getString("name"))
        assertEquals(5L, file.getLong("size"))
        assertEquals("my cv", String(Base64.getDecoder().decode(file.getString("data"))))
    }

    @Test fun aBiggerFileGoesUpToTheLinkedComputerAndSaysWhere() = runBlocking {
        val big = File(root, "Download/video.mp4"); java.io.RandomAccessFile(big, "rw").use { it.setLength(DeviceTools.MAX_INLINE_FILE + 1) }
        var sent: File? = null
        val tool = PhoneFileGetTool(app, { session }, { root }, { null }) { _, f -> sent = f; JSONObject().put("path", "/srv/agent/attachments/2026-12-08/video.mp4") }
        val said = tool.run(JSONObject().put("path", "Download/video.mp4"), Ctx(null))
        assertEquals(big.canonicalPath, sent!!.canonicalPath)
        assertTrue(said, said.contains("/srv/agent/attachments/2026-12-08/video.mp4") && said.contains("linked"))
        assertTrue("nothing inline", DeviceTools.shaped("phone_file_get", said) is String)
    }

    @Test fun takingAFileSaysWhyWhenItCannot() = runBlocking {
        val tool = PhoneFileGetTool(app, { session }, { root }, { null }) { _, _ -> error("not reached") }
        assertTrue(tool.run(JSONObject().put("path", "Download/none.pdf"), Ctx(null)).contains("Nothing at"))
        assertTrue(tool.run(JSONObject().put("path", "DCIM"), Ctx(null)).contains("is a folder"))
        val big = File(root, "Download/big.bin"); java.io.RandomAccessFile(big, "rw").use { it.setLength(PhoneFileGetTool.MAX_BYTES + 1) }
        assertTrue(tool.run(JSONObject().put("path", "Download/big.bin"), Ctx(null)).contains("up to 20.0 MB"))
        val mid = File(root, "Download/mid.bin"); java.io.RandomAccessFile(mid, "rw").use { it.setLength(DeviceTools.MAX_INLINE_FILE + 1) }
        val unlinked = PhoneFileGetTool(app, { null }, { root }, { null }) { _, _ -> error("not reached") }
        assertTrue(unlinked.run(JSONObject().put("path", "Download/mid.bin"), Ctx(null)).contains("isn't linked"))
        val noAccess = PhoneFileGetTool(app, { session }, { root }, { "no access: All files access is off" }) { _, _ -> error("not reached") }
        assertTrue(noAccess.run(JSONObject().put("path", "Download/cv.pdf"), Ctx(null)).contains("All files access"))
    }

    @Test fun theFileToolsAreLentToLinkedComputersInTheFilesGroup() {
        assertTrue("phone_file_get" in DeviceTools.LENT && "phone_files_organise" in DeviceTools.LENT)
        assertEquals("files", DeviceTools.groupOf("phone_file_get")); assertEquals("files", DeviceTools.groupOf("phone_files_organise"))
        assertTrue("the desktop cuts a description at 600 characters", organise().spec.description.length <= 600)
        assertTrue(PhoneFileGetTool(app).spec.description.length <= 600)
    }

    // ---- a file sent TO the phone, the way the desktop's file relay sends it ----

    @Test fun aFileSentToThePhoneInChunksAnswersAsAnObjectTheRelayReads() = runBlocking {
        // devices/sync.ts reads the answer as an object; the JSON text the phone used to send failed every chunk.
        val bytes = ByteArray(700 * 1024) { (it % 251).toByte() }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val id = java.util.UUID.randomUUID().toString()
        val chunk = 512 * 1024
        val tool = ReceiveFileTool(app)
        val first = JSONObject().put("transferId", id).put("index", 0).put("dataBase64", Base64.getEncoder().encodeToString(bytes.copyOfRange(0, chunk)))
            .put("name", "report.bin").put("size", bytes.size).put("sha256", sha).put("total", 2)
        val a = DeviceTools.shaped("receive_file", tool.run(first, Ctx(null)))
        assertTrue("an object, not text", a is JSONObject)
        assertEquals("partial", (a as JSONObject).getString("status")); assertEquals(1, a.getInt("nextIndex"))
        val second = JSONObject().put("transferId", id).put("index", 1).put("dataBase64", Base64.getEncoder().encodeToString(bytes.copyOfRange(chunk, bytes.size)))
        val b = DeviceTools.shaped("receive_file", tool.run(second, Ctx(null))) as JSONObject
        assertEquals("received", b.getString("status")); assertEquals(bytes.size.toLong(), b.getLong("bytes")); assertTrue(b.getString("path").isNotBlank())
        assertTrue("its copy for the chat card", File(app.filesDir, "received/report.bin").readBytes().contentEquals(bytes))
        // The relay may send the last chunk again when its answer was lost: the same answer, and no second card.
        val cards = { runBlocking { com.past9.phoneaos.App.graph(app).db.chat().all().first() }.count { it.text == "report.bin" } }
        val before = cards()
        val repeat = DeviceTools.shaped("receive_file", tool.run(second, Ctx(null))) as JSONObject
        assertEquals("received", repeat.getString("status"))
        assertEquals(before, cards())
        // Every other tool still answers in text.
        assertEquals("plain", DeviceTools.shaped("phone_files", "plain"))
    }
}
