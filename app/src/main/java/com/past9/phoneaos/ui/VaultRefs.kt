package com.past9.phoneaos.ui

import org.json.JSONArray

/** Only public metadata crosses into the renderer. Match desktop lib/vaultChip.ts. */
internal data class VaultRef(val text: String) {
    val field = text.substringAfterLast('.', "").takeIf { fieldName.matches(it) }
    val ref = if (field == null) text else text.substringBeforeLast('.')

    fun find(items: List<VaultItem>): VaultItem? {
        fun exact(s: String) = items.firstOrNull { it.ref.equals(s, true) }
            ?: items.firstOrNull { it.id == text || it.id == s.lowercase() }
            ?: items.firstOrNull { it.name.equals(s, true) }
        return exact(text) ?: exact(ref) ?: items.singleOrNull { it.name.contains(text, true) || it.ref.contains(text, true) }
    }

    fun fieldFor(item: VaultItem) = if (item.ref.equals(text, true) || item.name.equals(text, true)) "" else field.orEmpty()

    fun label(item: VaultItem?): String {
        val base = item?.name ?: ref
        return if (field == null || (item != null && fieldFor(item).isEmpty()) || field == defaults[item?.kind]) base else "$base - $field"
    }

    companion object {
        private val fieldName = Regex("[A-Za-z][A-Za-z0-9_-]{0,31}")
        private val defaults = mapOf("login" to "password", "api_key" to "key", "token" to "token", "note" to "text", "passkey" to "privateKey")
        private const val INNER = "([A-Za-z0-9][A-Za-z0-9._-]{0,96})"
        private val token = Regex("""(?:([`]+)[ \t]*)?(?:\[(?i:vault):$INNER\]|\{\{(?i:vault):$INNER\}\})(?:[ \t]*\1)?""")
        fun contains(text: String) = text.contains("vault:", true) && token.containsMatchIn(text)

        fun split(text: String): List<Run> = buildList {
            var start = 0
            for (hit in token.findAll(text)) {
                if (hit.range.first > start) add(Run.Plain(text.substring(start, hit.range.first)))
                add(Run.Key(VaultRef(hit.groupValues[2].ifEmpty { hit.groupValues[3] })))
                start = hit.range.last + 1
            }
            if (start < text.length) add(Run.Plain(text.substring(start)))
        }

        // Android notification surfaces cannot contain Compose controls. Keep the tap in chat.
        fun notice(text: String) = if (contains(text)) "Vault item · Open chat to view" else text
    }

    sealed interface Run {
        data class Plain(val text: String) : Run
        data class Key(val ref: VaultRef) : Run
    }
}

internal data class VaultItem(val id: String, val ref: String, val name: String, val kind: String, val hasValue: Boolean) {
    companion object {
        fun read(rows: JSONArray) = List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            VaultItem(row.getString("id"), row.getString("ref"), row.getString("name"), row.getString("kind"),
                row.getJSONArray("fields").length() > 0)
        }
    }
}
