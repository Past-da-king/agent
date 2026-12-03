# Real-time seeing: "when you see X, tell me"

The Live voice agent watches the screen (or the camera) continuously and speaks up the moment it sees what he asked for,
without being asked again. Built 3 Dec 2026 on `feat/see-live-1203`, on top of `feat/gemini-4-live`.

## The flow

1. He says "tell me when you see a red button" (Live assistant sheet, or a call).
2. The model calls the `watch_for` tool with `what` (his own words) and `source` (`screen` or `camera`).
3. `SeeLive.arm` arms the watch. If nothing is shared yet it answers `sharing: false, need: screen_share` and the sheet
   shows one button (only he can allow a screen share); the model says one short line, nothing more.
4. Frames flow at the rate the governor allows, and proactive video lets the model start a turn by itself when a frame
   matches. It says one short line, then stays silent.
5. He says stop, taps Stop, or the sheet closes: `stop_watching`, `SeeLive.stop(SAID_STOP)`, or
   `SeeLive.stopCapture(SHEET_CLOSED)`. The share goes down with it.
6. The share going away by itself (revoked in the system) ends the watch with `SOURCE_LOST` and one line saying so.

## The exact API setup (Google's names, checked on the real API)

From <https://ai.google.dev/gemini-api/docs/live-api/capabilities#proactive-video> and
<https://ai.google.dev/api/live#ProactivityConfig>:

- `setup.proactivity.proactiveAudio` — always `true`. gemini-4-live REFUSES `false`: close 1007 "Explicitly disabling
  proactive audio is not supported for this model."
- `setup.proactivity.proactiveVideo` — `true` only on gemini-4-live ([LiveProactive.supportsVideo]).
- `setup.realtimeInputConfig.turnCoverage` = `TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO` (proactive video needs it).
- `setup.sessionResumption` + `setup.contextWindowCompression.slidingWindow` — an audio+video session dies at about two
  minutes without them.
- Video in: `realtimeInput.video` = `{data: base64 jpeg, mimeType: "image/jpeg"}`, **at most one frame per second**
  (the documented maximum; four a second is accepted but no faster to answer, and costs four times as much).
- `enableAffectiveDialog` is NEVER sent: not supported on gemini-4-live.
- `serverContent.interactionStatus` is read when it comes, but nothing depends on it (it did not appear in the real runs).

Verified 3 Dec 2026 with his voice key on `models/gemini-4-live`: a setup with these fields returns `setupComplete`; the
same setup with `proactiveAudio: false` is refused; with `proactiveVideo` a session with no prompt at all spoke unprompted
from a red frame (1.2 s after the frame, 2 frames), and with the same frames but no proactivity it stayed silent.

## The frames (who decides the rate)

`SeeGovernor` (pure Kotlin, `SeeWatch.kt`):

| State | Frames |
| --- | --- |
| No watch armed | **none at all** — a share with nothing to watch costs zero frames and zero tokens |
| Armed, picture changed | 1 per second (the API maximum) |
| Armed, picture still | none, then one keepalive every 8 s after 6 still looks |
| Screen off / not visible | none |
| Battery ≤ 15% and not charging | at most one every 4 s |

Looking and sending are separate: a look is a cheap conversion of the newest screen image plus a 16x16 luma grid
(`SeeGrid`), and only a look worth sending becomes a frame. The Live assistant's older on-demand screenshot path
(`LiveFrames`) stands down while a watch is armed, so two senders never exceed 1 fps.

## Pieces

- `assist/SeeService.kt` — foreground service (`mediaProjection|camera`): MediaProjection + VirtualDisplay + ImageReader
  for the screen, CameraX RGBA ImageAnalysis for the camera. Converts on demand, drops everything else.
- `assist/SeeLive.kt` — the one object: watch state, governor, stats, battery, visibility, and the pipe into `LiveSession`.
- `assist/SeeWatch.kt` — `WatchState`, `SeeGovernor`, `SeeStats` (pure, tested).
- `assist/SeeGrid.kt` — the 16x16 brightness grid for the change check.
- `voice/LiveProactive.kt` — the proactivity fields and which models get them.
- `voice/LiveSession.kt` — `proactivity` + `turnCoverage` in the setup (dropped and retried on 1007), `sendVideo`, and the
  video-frame counter.
- `assist/LiveAssistCore.watchBlock` — the whole watching BEHAVIOUR as instruction: confirm once, then silence, one short
  line when seen, never repeat, stop on `stop_watching`.
- `assist/LiveSheet.kt` `SeeBar` — the on-screen indicator (pulsing dot, what is being watched, how many times it spoke
  up) and one tap to stop. Slide-up sheet, app tokens, light and dark.

## The finished call

The call record keeps `model`: the model the session actually connected with after the token or fallback resolved
(`LiveAuth.record(..., model)` and `LiveAuth.callMeta`), so a real call on his phone proves which model answered.

## Traps learned the hard way

- Continuous audio with no end of turn keeps the server in a turn, and proactive video does not start one meanwhile. Send
  the silence + `audioStreamEnd`, or let the VAD close the turn, before expecting an unprompted answer.
- Letting the session go quiet stops the watching: keep pumping frames while a watch is armed (the governor's keepalive
  does this).
- A watch armed with no capture must not claim to be watching: it says `sharing: false` and waits for his button.
