package com.past9.phoneaos.voice

/**
 * The Live model a call asks for, in ONE place.
 *
 * gemini-4-live is the Live model his Google key reaches (checked against GET /v1beta/models on 3 Dec 2026: displayName
 * "Gemini 4 Live", supports bidiGenerateContent). The others in [ORDER] are never a matter of taste: they are only asked
 * for when the API says the model we asked for is not there (see [LiveSession]'s setup refusal), so a phone on a key
 * without gemini-4-live still gets a call.
 *
 * A computer's one-use token still wins: it names the model ITS key is locked to ([LiveAuth.Token.Ok.model]) and that is
 * always the model asked for first; only a blank model falls back to [DEFAULT]. The voice ("Kore") and dictation's
 * transcribe model are not touched by anything here.
 */
object LiveModels {
    /** The model a call uses when nothing better was handed to it. */
    const val DEFAULT = "gemini-4-live"

    /** Newest first. Only "this model is not available" moves down this list; a bad key or a dead network never does. */
    val ORDER: List<String> = listOf(DEFAULT, "gemini-3.8-live", "gemini-3.1-flash-live-preview")

    /** The API names models "models/gemini-4-live"; that is the same model as "gemini-4-live". */
    fun bare(model: String): String = model.trim().removePrefix("models/")

    /** The model to try after [model] was refused as unavailable here, or null when there is nothing after it. */
    fun after(model: String): String? {
        val i = ORDER.indexOf(bare(model))
        return if (i >= 0 && i + 1 < ORDER.size) ORDER[i + 1] else null
    }

    /**
     * Does this answer say the MODEL is not there, rather than the key, the quota or the network?
     *
     * Google's own words for it: "models/gemini-4-live is not found for API version v1beta, or is not supported for
     * bidiGenerateContent. Call ListModels to see the list of available models and their supported methods." A refused
     * key or an exhausted quota says key/quota, and a dead network says nothing at all: neither may change the model.
     */
    fun unavailable(code: Int?, reason: String?): Boolean {
        val r = reason.orEmpty().lowercase()
        if (r.isBlank()) return false
        if (listOf("key", "quota", "permission", "unauthor", "timeout", "timed out", "failed to connect", "unable to resolve").any { r.contains(it) }) return false
        val saysModel = r.contains("model")
        val refusal = listOf("not found", "not supported", "unsupported", "does not support", "is not available", "no such", "invalid", "unknown")
            .any { r.contains(it) }
        return saysModel && refusal
    }
}
