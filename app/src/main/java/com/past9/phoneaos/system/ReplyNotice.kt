package com.past9.phoneaos.system

import com.past9.phoneaos.ui.VaultRef
import com.past9.phoneaos.ui.openui.OpenUiLang

/**
 * What a finished turn's notification says, and whether it should be posted at all (4 Dec 2026: ten empty-looking
 * notifications in twelve minutes, one for every internal report the main agent took a turn on).
 */
object ReplyNotice {
    private val CARD = Regex("```openui[^\\n]*\\n([\\s\\S]*?)(```|\\z)")
    private val NOTHING = listOf("nothing new", "nothing that needs you")

    /** How often a turn nobody asked for may ring. */
    const val QUIET_MS = 2 * 60_000L

    /** The reply's plain words: no cards, no code, no markdown marks. */
    fun prose(reply: String): String {
        val bare = reply.replace(Regex("```[\\s\\S]*?```"), " ").substringBefore("```")
        return bare.replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
            .replace(Regex("(?m)^[ \\t]*[#>*+-]+[ \\t]+"), "")
            .replace(Regex("\\*\\*|__"), "")
            .replace(Regex("(?m)^[ \\t]*#+"), "")
            .replace(Regex("\\s+"), " ").trim()
    }

    /** The first card header of the reply: its title and subtitle. */
    fun header(reply: String): String {
        for (block in CARD.findAll(reply)) {
            var found: OpenUiLang.Node? = null
            fun walk(v: Any?) {
                if (found != null) return
                when (v) {
                    is OpenUiLang.Node -> if (v.type == "CardHeader") found = v else v.props.values.forEach { walk(it) }
                    is List<*> -> v.forEach { walk(it) }
                }
            }
            walk(OpenUiLang.render(OpenUiLang.parse(block.groupValues[1])).root)
            val line = listOfNotNull(found?.props?.get("title") as? String, found?.props?.get("subtitle") as? String)
                .filter { it.isNotBlank() }.joinToString(": ")
            if (line.isNotBlank()) return line
        }
        return ""
    }

    /**
     * The notification's text, or null for no notification. An [internal] turn (set off by a helper, project chat,
     * routine or card, not by the person) speaks only when it wrote words that are news. An answer to the person
     * always speaks: its words, else its card's header or titles, else [fallback].
     */
    fun text(reply: String, internal: Boolean, fallback: String): String? {
        if (VaultRef.contains(reply) && !internal) return VaultRef.notice(reply)
        val prose = VaultRef.notice(prose(reply))
        if (internal) return prose.takeUnless { p -> p.isEmpty() || NOTHING.any { p.startsWith(it, ignoreCase = true) } }
        if (reply.isBlank()) return null
        return prose.ifEmpty { header(reply).ifEmpty { prose(OpenUiLang.plainText(reply)).ifEmpty { fallback } } }
    }
}
