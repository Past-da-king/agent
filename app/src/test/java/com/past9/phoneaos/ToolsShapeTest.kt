package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveAssistCore
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The setup's tools[] is what ended every Live call on 3 Dec 2026: watch_for was added as a bare function object
 * ({name, description, parameters}) instead of inside a functionDeclarations array, and the server refused the
 * setup with 1007 Unknown name "name" at 'setup.tools[1]'. Every entry must be declarations or a search tool.
 */
class ToolsShapeTest {

    @Test fun everyToolsEntryIsDeclarationsOrGoogleSearch() {
        val tools = LiveAssistCore.tools()
        assertTrue("a setup needs at least one tool entry", tools.length() >= 1)
        for (i in 0 until tools.length()) {
            val keys = tools.getJSONObject(i).keys().asSequence().toList()
            assertTrue("tools[$i] has $keys", keys.isNotEmpty() && keys.all { it == "functionDeclarations" || it == "googleSearch" })
            assertTrue("tools[$i] is a bare function object: $keys", tools.getJSONObject(i).optString("name").isEmpty())
        }
    }

    @Test fun theWatchToolsAreDeclaredInsideTheDeclarations() {
        val tools = LiveAssistCore.tools()
        val names = mutableListOf<String>()
        for (i in 0 until tools.length()) {
            val fns = tools.getJSONObject(i).optJSONArray("functionDeclarations") ?: continue
            for (j in 0 until fns.length()) names += fns.getJSONObject(j).getString("name")
        }
        assertTrue("watch_for declared: $names", names.contains("watch_for"))
        assertTrue("stop_watching declared: $names", names.contains("stop_watching"))
        assertTrue("the old tools are still there: $names", names.contains("delegate") || names.size >= 4)
    }
}
