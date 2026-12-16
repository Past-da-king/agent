#!/usr/bin/env node
/**
 * End-to-end real-node Gemini Live turn test:
 * Pairs against local impetix (127.0.0.1:7787), mints a real voice.liveToken,
 * connects to BidiGenerateContentConstrained with the exact iOS LiveCallWire.setupMessage payload,
 * streams real 16 kHz mono Int16 PCM speech in 100 ms (3200-byte) chunks,
 * and asserts audioOutBytes > 0 (24 kHz PCM response audio from Gemini Live).
 *
 * Usage:
 *   PAIR_CODE=<code> WAV_PATH=<path-to-16k-wav> node ios/Node/live-turn-proof.mjs
 */
import https from "node:https";
import { readFileSync } from "node:fs";

const pairCode = process.env.PAIR_CODE;
const wavPath = process.env.WAV_PATH;
if (!pairCode || !wavPath) {
  console.error("Usage: PAIR_CODE=<code> WAV_PATH=<16k-mono-pcm16.wav> node live-turn-proof.mjs");
  process.exit(2);
}

process.env.NODE_TLS_REJECT_UNAUTHORIZED = "0";

function stripWavHeader(buf) {
  if (buf.length > 44 && buf.subarray(0, 4).toString("ascii") === "RIFF") {
    let off = 12;
    while (off + 8 <= buf.length) {
      const id = buf.subarray(off, off + 4).toString("ascii");
      const size = buf.readUInt32LE(off + 4);
      if (id === "data") return buf.subarray(off + 8, Math.min(buf.length, off + 8 + size));
      off += 8 + size;
    }
    return buf.subarray(44);
  }
  return buf;
}

async function postJson(url, body) {
  return new Promise((resolve, reject) => {
    const req = https.request(url, { method: "POST", headers: { "Content-Type": "application/json" }, rejectUnauthorized: false }, (res) => {
      let data = "";
      res.on("data", (c) => (data += c));
      res.on("end", () => resolve({ status: res.statusCode, body: JSON.parse(data || "{}") }));
    });
    req.on("error", reject);
    req.write(JSON.stringify(body));
    req.end();
  });
}

const pairRes = await postJson("https://127.0.0.1:7787/v1/pair", {
  code: pairCode,
  device: { name: "iOS-Live-Turn-Test", kind: "phone", platform: "ios", appVersion: "0.2.0", screen: { width: 393, height: 852 }, canOpenLinks: true, canReceiveFiles: true, canShowMedia: true, fingerprint: "", urls: [] },
  wantRoles: ["screen"]
});
if (pairRes.status !== 200) {
  console.error("PAIR FAILED:", pairRes.status, pairRes.body);
  process.exit(1);
}

const rpc = new WebSocket("wss://127.0.0.1:7787/v1/rpc", {
  headers: { Authorization: "Bearer " + pairRes.body.pass }
});
const pending = new Map();
rpc.addEventListener("message", (ev) => {
  const m = JSON.parse(typeof ev.data === "string" ? ev.data : Buffer.from(ev.data).toString("utf8"));
  if (m.type === "result" && pending.has(m.id)) {
    const { resolve, reject } = pending.get(m.id);
    pending.delete(m.id);
    if (m.ok) resolve(m.value); else reject(new Error(m.error || "rpc failed"));
  }
});
await new Promise((res, rej) => { rpc.addEventListener("open", res, { once: true }); rpc.addEventListener("error", rej, { once: true }); });
rpc.send(JSON.stringify({ type: "hello", device: { name: "iOS-Live-Turn-Test", kind: "phone", platform: "ios" }, tools: [] }));

let seq = 1;
function call(method, args = []) {
  return new Promise((resolve, reject) => {
    const id = "t-" + seq++;
    pending.set(id, { resolve, reject });
    rpc.send(JSON.stringify({ type: "call", id, method, args }));
    setTimeout(() => { if (pending.has(id)) { pending.delete(id); reject(new Error("timeout " + method)); } }, 20000);
  });
}

const tok = await call("voice.liveToken", []);
if (!tok?.ok) {
  console.error("voice.liveToken failed:", tok);
  rpc.close();
  process.exit(1);
}
const targets = await call("voice.callTargets", []);
const settings = await call("settings.get", []);
const agentName = settings?.agentName || "Hina";
const userName = settings?.userName || "Ayanda";

const pcm = stripWavHeader(readFileSync(wavPath));
const endpoint = `${tok.url}?access_token=${tok.token}`;
const setup = {
  setup: {
    model: tok.model.startsWith("models/") ? tok.model : `models/${tok.model}`,
    generationConfig: {
      responseModalities: ["AUDIO"],
      speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName: tok.voice || "Kore" } } }
    },
    systemInstruction: {
      parts: [{ text: `You are ${agentName}, ${userName}'s personal agent on a live voice call. Answer in one short sentence.` }]
    },
    inputAudioTranscription: {},
    outputAudioTranscription: {},
    realtimeInputConfig: { automaticActivityDetection: {} },
    sessionResumption: {},
    contextWindowCompression: { slidingWindow: {} }
  }
};

const result = await new Promise((resolve, reject) => {
  const started = Date.now();
  const gws = new WebSocket(endpoint);
  let setupComplete = false;
  let audioInBytes = 0;
  let audioOutBytes = 0;
  let audioChunksOut = 0;
  let inTranscript = "";
  let outTranscript = "";
  let finished = false;
  const done = (ok, err) => {
    if (finished) return;
    finished = true;
    clearTimeout(timer);
    try { gws.close(); } catch {}
    if (ok) resolve({ deviceId: pairRes.body.deviceId, model: tok.model, voice: tok.voice, targetsCount: Array.isArray(targets) ? targets.length : 0, setupComplete, audioInBytes, audioOutBytes, audioChunksOut, inTranscript: inTranscript.trim(), outTranscript: outTranscript.trim(), elapsedMs: Date.now() - started });
    else reject(err);
  };
  const timer = setTimeout(() => done(audioOutBytes > 0, new Error(`Timed out waiting for response audio (audioIn=${audioInBytes}, audioOut=${audioOutBytes})`)), 25000);

  gws.addEventListener("open", () => gws.send(JSON.stringify(setup)));
  gws.addEventListener("message", async (ev) => {
    const raw = typeof ev.data === "string" ? ev.data : await ev.data.text();
    const msg = JSON.parse(raw);
    if (msg.setupComplete && !setupComplete) {
      setupComplete = true;
      // Stream 16 kHz mono Int16 PCM in exact 100 ms (3,200-byte) chunks, then 600 ms silence + audioStreamEnd.
      const chunkBytes = 3200;
      for (let off = 0; off < pcm.length; off += chunkBytes) {
        const slice = pcm.subarray(off, Math.min(pcm.length, off + chunkBytes));
        audioInBytes += slice.length;
        gws.send(JSON.stringify({ realtimeInput: { audio: { data: slice.toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
        await new Promise((r) => setTimeout(r, 40));
      }
      const silence = Buffer.alloc(chunkBytes);
      for (let i = 0; i < 6; i++) {
        gws.send(JSON.stringify({ realtimeInput: { audio: { data: silence.toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
        await new Promise((r) => setTimeout(r, 40));
      }
      gws.send(JSON.stringify({ realtimeInput: { audioStreamEnd: true } }));
    }
    const sc = msg.serverContent;
    if (sc) {
      if (sc.inputTranscription?.text) inTranscript += sc.inputTranscription.text;
      if (sc.outputTranscription?.text) outTranscript += sc.outputTranscription.text;
      for (const part of sc.modelTurn?.parts ?? []) {
        if (part.inlineData?.data) {
          audioOutBytes += Buffer.from(part.inlineData.data, "base64").length;
          audioChunksOut += 1;
        }
      }
      if (sc.turnComplete && audioOutBytes > 0) done(true);
    }
  });
  gws.addEventListener("close", (ev) => {
    if (!finished) done(audioOutBytes > 0, new Error(`WS closed (${ev.code}): ${ev.reason}`));
  });
  gws.addEventListener("error", (err) => done(false, new Error(String(err.message || err))));
});

rpc.close();
console.log(JSON.stringify(result, null, 2));
if (!(result.setupComplete && result.audioInBytes > 0 && result.audioOutBytes > 0)) {
  process.exit(1);
}
