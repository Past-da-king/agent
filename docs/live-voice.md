# Live voice in the assistant

The assistant sheet (side key, corner swipe, wake word) can open a Gemini Live session instead of the one-request
input. Settings > Default assistant > "Live voice in the assistant" (off by default).

## What it does
- Background updates and approvals go in as context (`turnComplete: false`), never as a turn.
- Talks naturally, answers aloud at once, can be talked over, minimises to a floating bubble (the agent's own mascot).
- **Looks at the screen only when asked** (0.15.89). Nothing is streamed: a picture or sound arriving on its own makes
  the model talk about it. `look_at_screen` takes one picture through the assistant path and it is read with that tool's
  answer. Needs "Let the assistant read the screen"; never a money app or a protected window.
- **Share audio never touches the microphone** (0.15.90): with "Listen with me" on, every mic chunk still goes to Live
  untouched, from its own AudioRecord. The captured playback is never streamed: the last 12 s of it follows right after
  he stops speaking (`MicGate` only notices when that is). Off ends the recording and the screen-capture consent at
  once. Android's screen-capture pop-up is skipped through Shizuku (`ProjectionConsent`), else it asks again.
- One tool, `hand_to_agent {request, context, include_screen?}`. The words on screen go with a hand-off; the picture only
  when `include_screen` is true.
- Long sessions: `sessionResumption` and `contextWindowCompression` (slidingWindow) are on in the setup. The latest
  resumption handle is kept; on `goAway` or a dropped socket the session reconnects with it, speech said in the gap is
  kept and sent in order, and the bubble stays LIVE.

## A live session is a call (the contract with the computer)
A live session is recorded exactly like a voice call, so the chat shows ONE collapsed call block with the hand-offs
and the transcript folded inside. It is never a user bubble.

### Hand-off (phone to computer): `voice.callHandoff`
The same RPC a voice call already uses. Existing arguments: `target` ("main"), `message`, `newChat`. A live hand-off adds:

| field | type | meaning |
|---|---|---|
| `origin` | string | always `"live_voice"` for a live session |
| `request` | string | Live's own wording of the job (a paraphrase) |
| `spoken` | string | what the user actually said just before it ("" when nothing was said yet) |
| `include_screen` | boolean | whether a picture of the screen is attached |
| `images` | `[{mime:"image/jpeg", data:<base64>}]` | only when `include_screen` is true |

`message` is the text for the agent: the request, a `[Live voice hand-off: ...]` note saying it is Live's wording plus the
user's own words in quotes, and the usual `[Assistant sheet ...]` note with the screen's words. A computer that ignores the
new fields still gets everything the agent needs in `message`. The computer should record the message with
`via: {from: "call"}` as it does for calls, so it is drawn as part of the call, not as something the user typed. A
computer without `voice.callHandoff` (old) falls back to `chat.send`.

On this phone's own agent (no computer) a hand-off is `runtime.send(text, images, fromCall = request)`: an "On it: ..."
activity row, no user bubble.

### Call record (phone to computer): `voice.callSave`
The existing record `{startedAt, durationMs, lines:[{who:"you"|"agent", text, at}]}` with two additions:

| field | value |
|---|---|
| `kind` | `"live_assistant"` (an ordinary call has none) |
| `source` | `"assistant_sheet"` |
| `handoffs` | `[{at, request, spoken, include_screen}]`, in order |

The computer stores it as its usual "call" row (keeping `kind` and `handoffs` in the row's meta) and draws the same
collapsed call block as for any call: title "Live voice · 3 min · 12 messages · 2 hand-offs", one-line summary "Handed to
your agent: <last request>", and inside, the transcript with each hand-off as "Sent to your agent" with the user's words
as a quote.

### On the phone
- A call row from the computer (`kind` "call") is drawn by `CallLogRow`; with `meta.kind == "live_assistant"` it reads
  `meta.handoffs`.
- This phone's own chat writes the session as call rows (`meta.call = true`, `meta.live = true`; a hand-off row also has
  `meta.handoff = true`, `meta.spoken`, `meta.include_screen`) which `CallRow` folds into one block.
- Both use `ui/screens/LiveCallParts.kt`.

## Code
`assist/`: `LiveHost` (owns the session), `LiveAssistant` (session, hand-offs, call record), `LiveAssistCore` (state, prompt,
tool, record), `LiveFrames` + `FrameLogic` (one look, gate, diff), `AssistScreenNow` (looks), `LiveBubble*`,
`LiveService` (microphone and media foreground service), `LiveToken`. `voice/`: `LiveSession` (the socket, resumption),
`SendGate`, `Earcon`, `LiveTiming`.


## Patient turn-taking, wait-for-me and answers read as written (0.15.64)

Sources: Google Live API capabilities, session management, tools and API reference
(https://aistudio.google.com/docs/live-api/capabilities, https://aistudio.google.com/docs/live-api/session-management,
https://aistudio.google.com/docs/live-api/tools, https://aistudio.google.com/api-reference/live).

**Setup values (every Live session except dictation)**

| Field | Default | Why |
|---|---|---|
| `realtimeInputConfig.automaticActivityDetection.endOfSpeechSensitivity` | `END_SENSITIVITY_LOW` | the server waits longer before it decides the turn is over |
| `...startOfSpeechSensitivity` | `START_SENSITIVITY_LOW` | a cough or a noise does not start a turn |
| `...silenceDurationMs` | 1400 (Quick 800, Very patient 2400) | Google's server default is about 800, so a 1.1 s pause mid-sentence ended his turn |
| `...prefixPaddingMs` | 200 (Quick 100, Very 250) | |
| Wait for me | off | `automaticActivityDetection.disabled: true`; the phone sends `activityStart` on Tap to talk and `activityEnd` on I'm done, and no sound in between |
| `contextWindowCompression` | `slidingWindow` and `triggerTokens` 100000 | a long call is trimmed instead of ending at about 15 minutes |
| `sessionResumption` | handle kept, used on goAway and drops | unchanged |
| `inputAudioTranscription.customVocabulary` | the agent's name, the user's name, the names of agents at work (up to 60) | names are transcribed right |
| `speechConfig.languageCode` | `en-US`; "Follow my language" leaves it out | |

Settings: Settings > Default assistant > How Live takes turns (Quick, Patient, Very patient; Wait for me; Follow my language). They apply to the next Live session.

If the server refuses a tuned field (close code 1007 before setup completes) the session retries once with the server's defaults, then without resumption fields.

**Nothing is sent to the model while he talks or while it is mid-answer.** `TurnHold` keeps announcements and [Context update] notes until he has been quiet for 1.8 s and the model has finished (Google: a clientContent message interrupts current generation; on gemini-3.8-live a note sent mid-speech derailed the answer).

**Answers are read as written.** A finished answer reaches Live as `[Agent result, speak as written] ... [End of agent result]` (markdown removed, up to 4000 characters, then "(The rest is in the chat.)"). Live's instruction says to read it as written and never summarise a summary. The hand-off to the agent says its reply is read aloud, so it writes the spoken version.

## Live never invents an outcome; replies and follow-ups come back (17 Nov 2026)

A call on 17 Nov 2026: Live said "On it. Done." before the agent had answered, invented "the PDF has been successfully uploaded" when nothing had been, then said "still in progress" after the agent had replied and after the upload finished. Causes and fixes (all in code, not only in wording):

- **Canned "Done." read as a result.** The sheet's state machine ends a hand-off with "Done." or "On it. The rest is in the chat." when the agent stopped without a word (no chat row). `LiveAssistCore.rows` framed that as `[Agent result, speak as written]`. Now a result needs a real agent row; the canned text is never spoken.
- **Tracker closed after the first reply.** `hand = null` on the first answer, so a second reply, a second hand-off's reply and a helper's result relayed minutes later were dropped. The tracker now follows the main chat for the whole call (`base` advances with each reply; every later agent row is read once, as written). `jobs` counts hand-offs not yet answered in words.
- **Tool answer.** `hand_to_agent` answers `sent_not_done` with `LiveTruth.ack`: the job is NOT done, say one holding line, never an outcome.
- **Claim guard.** At the end of each of its turns, `LiveTruth.claimsOutcome` checks what the voice said; with a job out and no agent reply delivered, a correction is announced (`correctionLine`).
- **No silent gap.** `lateDue` fires once after `LiveTruth.LATE_MS` (20 s): the voice says it is still working and keeps listening. The session does not idle-end while a job is out (cap 10 min).
- **After the call.** `LivePending` keeps where the call stopped following. `LiveHost.watchAway` notifies when the agent replies later; the next call opens by reading those replies as written.
- **His words.** The hand-off carries `spoken` top-level and in the note (falls back to the growing transcript); the instructions and the `request` field forbid turning an unsure word into a name.
- **Turns into the main chat as they happen.** `voice.callTurn` {session, startedAt, index, who, text, at} per finalised turn (computer: one `call` row per session, collapsed, never a user bubble; the final `voice.callSave` finishes the same row). On this phone the same turns are call rows. The previous call's words (newest first, bounded) go into the next call's instructions (`LiveHistory`, `LiveTruth.previousCall`).

Proof: `scripts/live-proof.mjs` runs the exact instructions, tool answer and framed replies against the real Gemini Live model (gemini-3.1-flash-live-preview and gemini-3.8-live): holding line only, "no result yet" when asked, late line once, each agent reply and the later helper result read as written. Tests: `LiveTruthTest`.

## Music, the call and the assistant (0.15.80, 27 Nov 2026)

He started a call while a song played and the call "acted stupid". Causes: audio focus was asked for only once Live had
connected, its answer was ignored, and a player that keeps going on a transient focus loss kept the song in the
microphone (the echo canceller only removes the agent's own voice), so Live's turn detection never heard a pause. The
assistant sheet with "Live voice in the assistant" off had no way into Live at all.

- `voice/MediaHold`: focus the moment a call (or the assistant's Live session, or its one-request listening) starts;
  700 ms later anything still playing is paused through its media session (needs notification access); on the way out
  focus is released and only what the hold paused is played again, unless he started something else meanwhile.
  Logged under `AosMediaHold` and `CallAgent` ("media hold: focus=... paused=[...]").
- `AudioRouter`: a headset that refuses the voice link (Bluetooth earbuds still streaming music) is tried again three
  times, 800 ms apart, before the call stays on the loudspeaker.
- The assist sheet always offers **Talk live** while he could speak, whatever the setting; if Live cannot start it says
  why and offers it again.
- `phone_logs` (lent group "logs", OFF by default, Settings > Linked computer): the app's own log lines, keys and tokens
  blanked, so a bad call can be read from the computer without a cable.
- Voice notes play by themselves again (`voice/VoiceAutoPlay`, Settings > Voice, on by default, speaker or earphones,
  music dipped): a linked computer's note waits for its audio and has it fetched on mobile data, instead of being marked
  heard before its audio arrived. Runs from the app's scope, in front or not.

## Out of the app, own tools, screen control (0.15.87, 3 Dec 2026)

- Leaving the sheet no longer ends the call: it floats. The bubble shows the newest line of what the agent is doing; a tap
  slides up the live action feed (`LiveFeed`, `LiveFeedSheet`) over the app he is in.
- Audio: Live speaks as `USAGE_ASSISTANT` and other sound only ducks while it speaks (`DuckFocus`). No communication mode and
  no Bluetooth call link, so with Bluetooth earbuds the phone's own microphone listens.
- Live's own tools (`LiveTools`): look_at_screen, location, notifications, read a page, open a link or app.
- Screen control (`LiveScreen`): the agents' background-screen tools, same gates, never passwords, hand over after 3 failures.
- `hand_to_agent` is answered at once and delivered behind the voice, waiting for the link when it is reconnecting.

## Live speaks (0.15.92)

Live is a voice window onto the same main chat. This replaces the earlier "quiet unless asked" rules. One path
(`LiveHost` > `LiveAssistant`) serves the sheet, the assistant-triggered call and the bubble or overlay.

- Every new main-chat message of the agent's is read out once, by its row id, in order, at the next pause: the answer
  to something he asked (voice or typed) in full, anything else short. No filtering by what it says.
- What he types during the call goes into the call as his turn; the main agent answers and Live reads it out.
- Kept quiet: screen frames and Listen-with-me audio unless he asks (or a watch is armed). Approvals stay on their card.
- His voice cuts it off, and nothing is sent over him. Loud noise with no words holds news back 8 s at most.
- `Insist`: his words, or an update, that get no sound and no tool call are put to the model once more
  (proactive audio lets it stay silent and gemini-4-live cannot turn that off).
- The call stays open while the main agent is working, up to 10 quiet minutes.
