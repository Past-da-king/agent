package com.past9.phoneaos.voice

import org.json.JSONObject

/**
 * The setup fields that let the model speak ON ITS OWN when a video frame matches what it was told to watch for.
 *
 * Every name here is from Google's own Live API pages, read 3 Dec 2026:
 *  - https://ai.google.dev/gemini-api/docs/live-api/capabilities#proactive-video — "Proactive video is supported on
 *    Gemini 4 Live (gemini-4-live) and is off by default. It requires proactive_audio enabled (default on gemini-4-live)
 *    and turn_coverage set to TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO (default) or TURN_INCLUDES_ALL_INPUT.
 *    Generation frequency scales with your video frame rate and increases token usage." It "watches the video stream and
 *    stays quiet while you work. It speaks unprompted only when the scene changes and visual help is useful".
 *  - https://ai.google.dev/api/live#ProactivityConfig — `proactiveAudio`: "the model can reject responding to the last
 *    prompt... stay silent if the user did not make a request, yet"; `proactiveVideo`: "the system might trigger a
 *    generation on each received image. This requires that proactiveAudio is enabled."
 *  - Affective dialogue is NOT supported on gemini-4-live ("omit enable_affective_dialog"), so it is never sent.
 *
 * Checked against the real API the same day with his voice key: a setup carrying proactiveAudio true + proactiveVideo
 * true + the turn coverage is accepted (setupComplete) and the model spoke unprompted from a frame; the same setup with
 * proactiveAudio false is REFUSED with close code 1007 "Explicitly disabling proactive audio is not supported for this
 * model." So proactiveAudio is never sent false, and a model that refuses the whole object still gets a call (see
 * [LiveSession], which drops these fields and reconnects).
 */
object LiveProactive {
    /** The turn coverage proactive video needs: the model's turn includes the detected speech AND every video frame. */
    const val TURN_COVERAGE = "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"

    /** The other value Google names as acceptable for proactive video: everything in, activity or not. */
    const val TURN_COVERAGE_ALL = "TURN_INCLUDES_ALL_INPUT"

    /** The `proactivity` object of the setup. proactiveAudio is always true: gemini-4-live refuses false. */
    fun json(video: Boolean): JSONObject =
        JSONObject().put("proactiveAudio", true).put("proactiveVideo", video)

    /**
     * Does this model support proactive VIDEO? Gemini 4 Live does (docs above). Anything else gets proactive audio only,
     * which is all a call needs to stay quiet and answer when spoken to.
     */
    fun supportsVideo(model: String): Boolean {
        val m = model.removePrefix("models/").lowercase()
        return m.startsWith("gemini-4-live")
    }
}
