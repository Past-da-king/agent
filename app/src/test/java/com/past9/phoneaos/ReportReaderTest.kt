package com.past9.phoneaos

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.ui.screens.*
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReportReaderTest {
    @get:Rule val rule = createComposeRule()

    @Test fun inlineReportOpensAfterRetry() {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java).build()
        try {
            val meta = JSONObject().put("title", "Forecast").put("markdown", "First paragraph\n\nSecond paragraph")
            val row = JSONObject().put("kind", "report").put("id", "forecast").put("meta", meta.toString())
            val item = RemoteRows.chat(row, RemoteIds())
            rule.setContent { AppTheme(dark = false) { ReportScreen(item.id, db.chat()) {} } }
            rule.waitUntil(10000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Try again")).fetchSemanticsNodes().isNotEmpty() }
            runBlocking { db.chat().insert(item) }
            rule.onNodeWithText("Try again").performClick()
            rule.waitUntil(10000) { rule.onAllNodes(androidx.compose.ui.test.hasText("First paragraph", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Second paragraph", substring = true).assertExists()
        } finally { db.close() }
    }

    @Test fun inlineWinsAndLegacyFilesStayScoped() {
        val file = File.createTempFile("report", ".md")
        file.writeText("# Title\n\nFirst line")
        val meta = JSONObject().put("path", file.path)
        assertNull(readReport(meta, File(file.parentFile, "reports")))
        assertEquals("First line", readReport(meta, file.parentFile!!)!!.body)
        assertEquals("Inline", readReport(meta.put("markdown", "Inline"), file.parentFile!!)!!.body)
    }
}
