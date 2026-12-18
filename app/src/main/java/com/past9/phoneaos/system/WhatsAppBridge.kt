package com.past9.phoneaos.system

import android.app.Notification
import android.service.notification.StatusBarNotification
import com.past9.phoneaos.Graph
import com.past9.phoneaos.agent.sharedHttp
import com.past9.phoneaos.remote.BrainChooser
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.LinkProblem
import com.past9.phoneaos.remote.Pinning
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RpcClient
import com.past9.phoneaos.remote.phoneFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal data class WhatsAppMessage(
    val key: String, val sender: String, val chat: String, val text: String, val time: Long, val group: Boolean,
) {
    val fingerprint: String get() = MessageDigest.getInstance("SHA-256")
        .digest("$key\u0000$text".toByteArray()).joinToString("") { "%02x".format(it) }

    fun wire(id: String) = JSONObject().put("id", id).put("sender", sender).put("chat", chat)
        .put("text", text).put("time", time).put("group", group)

    companion object {
        fun read(sbn: StatusBarNotification): WhatsAppMessage? {
            if (sbn.packageName !in setOf("com.whatsapp", "com.whatsapp.w4b")) return null
            val n = sbn.notification
            if (n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) != 0 ||
                n.category == Notification.CATEGORY_CALL) return null
            val extras = n.extras
            @Suppress("DEPRECATION")
            val latest = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.let {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(it).lastOrNull()
            }
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
            val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty().trim()
            val chat = conversation.ifBlank { title }.take(256)
            val raw = latest?.text ?: extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            val group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            val sender = latest?.senderPerson?.name?.toString().orEmpty().trim().ifBlank { chat }.take(256)
            val text = preview(raw?.toString().orEmpty(), latest?.dataMimeType)
            if (chat.isBlank() || text.isBlank()) return null
            return WhatsAppMessage(sbn.key, sender, chat, text.take(4000), latest?.timestamp?.takeIf { it > 0 } ?: sbn.postTime, group)
        }

        fun preview(raw: String, mime: String?): String {
            val text = raw.trim()
            return when {
                mime?.startsWith("audio/") == true || text.startsWith("🎤") || text.startsWith("🎙") ||
                    text.equals("Voice message", true) || text.equals("Voice note", true) -> "[voice note]"
                mime?.startsWith("image/") == true || text.startsWith("📷") || text.startsWith("📸") ||
                    text.equals("Photo", true) || text.equals("Image", true) -> "[photo]"
                else -> text
            }
        }
    }
}

/** A durable, per-mesh queue. The RPC reply is the receipt; loss of that reply retries the same event id. */
internal class WhatsAppBridge(private val graph: Graph) {
    private val storage = Mutex()
    private val kick = Channel<Unit>(Channel.CONFLATED)

    init {
        graph.scope.launch(Dispatchers.IO) {
            for (signal in kick) {
                val link = RemoteHub.link.value?.takeIf { it.on } ?: continue
                try {
                    drain(link)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("WhatsAppBridge", "Delivery unavailable; the queue will retry.")
                }
                if (next(link) != null) {
                    withTimeoutOrNull(30_000) { kick.receive() }
                    kick.trySend(Unit)
                }
            }
        }
    }

    fun flush() {
        kick.trySend(Unit)
    }

    fun capture(notification: StatusBarNotification) {
        if (!graph.settings.state.value.whatsappBridge) return
        val message = runCatching { WhatsAppMessage.read(notification) }.getOrNull() ?: return
        graph.scope.launch(Dispatchers.IO) {
            RemoteHub.init(graph.app)
            storage.withLock {
                val link = RemoteHub.link.value?.takeIf { it.on } ?: return@withLock
                if (!graph.settings.state.value.whatsappBridge) return@withLock
                val queue = load(link.meshId)
                val now = System.currentTimeMillis()
                val seen = queue.getJSONObject("seen")
                val fingerprint = message.fingerprint
                if (now - seen.optLong(fingerprint) < DEDUPE_MS) return@withLock
                seen.keys().asSequence().filter { now - seen.getLong(it) >= DEDUPE_MS }.toList().forEach(seen::remove)
                seen.put(fingerprint, now)
                val id = UUID.randomUUID().toString()
                queue.getJSONObject("pending").put(id, message.wire(id))
                graph.settings.writeWhatsAppQueue(queue.toString())
            }
            flush()
        }
    }

    fun clear() = graph.scope.launch(Dispatchers.IO) {
        storage.withLock {
            if (!graph.settings.state.value.whatsappBridge || RemoteHub.link.value == null) graph.settings.writeWhatsAppQueue(null)
        }
    }

    private suspend fun next(link: Link): JSONObject? = storage.withLock {
        if (RemoteHub.link.value?.meshId != link.meshId || RemoteHub.link.value?.on != true ||
            !graph.settings.state.value.whatsappBridge) return@withLock null
        val pending = load(link.meshId).getJSONObject("pending")
        pending.keys().asSequence().map(pending::getJSONObject).minByOrNull { it.getLong("time") }
    }

    private suspend fun drain(link: Link) {
        if (next(link) == null) return
        // The chat and wake channels may prefer the PC. Discover the bridge through the same
        // pinned device RPC transport, then send all pending previews over that one connection.
        for (brain in BrainChooser.ordered(link.brains)) {
            if (brain.fp.isBlank()) continue
            val http = Pinning.client(sharedHttp, Pinning.PinnedTrust({ listOf(brain.fp) }))
            for (url in brain.urls) {
                val connected = CompletableDeferred<Boolean>()
                val rpc = RpcClient(http, url, link.pass, {
                    JSONObject().put("device", phoneFacts(graph.app).toJson().put("wakeOnly", true))
                }, object : RpcClient.Listener {
                    override fun onOpen(rpc: RpcClient) { connected.complete(true) }
                    override fun onEvent(rpc: RpcClient, name: String, payload: Any?) = Unit
                    override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) {
                        connected.complete(false)
                    }
                })
                try {
                    rpc.connect()
                    if (withTimeoutOrNull(4_000) { connected.await() } != true) continue
                    val supported = try {
                        withTimeoutOrNull(4_000) { rpc.call(RPC, emptyList()) } == true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    if (!supported) break
                    while (true) {
                        val event = next(link) ?: break
                        if (withTimeoutOrNull(8_000) { rpc.call(RPC, listOf(event)) } != true) return
                        storage.withLock {
                            if (RemoteHub.link.value?.meshId != link.meshId || !graph.settings.state.value.whatsappBridge) return@withLock
                            val queue = load(link.meshId)
                            queue.getJSONObject("pending").remove(event.getString("id"))
                            graph.settings.writeWhatsAppQueue(queue.toString())
                        }
                    }
                    return
                } finally {
                    rpc.close()
                }
            }
        }
    }

    private fun load(mesh: String): JSONObject = graph.settings.readWhatsAppQueue()?.let(::JSONObject)
        ?.takeIf { it.optString("mesh") == mesh && it.optLong("epoch") == graph.settings.whatsappBridgeEpoch() }
        ?: JSONObject().put("mesh", mesh).put("epoch", graph.settings.whatsappBridgeEpoch())
            .put("seen", JSONObject()).put("pending", JSONObject())

    private companion object {
        const val RPC = "phone.whatsappMessage"
        const val DEDUPE_MS = 10 * 60_000L
    }
}
