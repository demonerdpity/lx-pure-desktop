package com.lxpure.music.core.sync

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonObject

internal data class LxQueuedDelta(
    val sequence: Long,
    val target: String?,
    val action: JsonObject,
    val expected: String? = null
)

internal interface LxAutoLedger {
    val count: Flow<Int>
    val mutations: Flow<*> get()=count
    suspend fun activate(serverId: String, snapshot: JsonObject): String?
    suspend fun project(snapshot: JsonObject, completed: Long? = null): String?
    suspend fun next(): LxQueuedDelta?
    suspend fun discard(sequence: Long)
    suspend fun disconnect()
}

internal data class LxSessionUpdate(val detail: String, val conflict: Long? = null)

internal fun overlayLxDeltas(snapshot: JsonObject, queue: List<LxQueuedDelta>): JsonObject {
    var view = snapshot
    for (pending in queue) {
        val decision = planLxDelta(view, pending.action, pending.expected)
        if (decision is LxDecision.Send) view = applyLxDelta(view, decision.action)
    }
    return view
}

/** Kept platform-neutral so the production coordinator can be tested against the official server. */
internal suspend fun runLxAutoSession(
    serverId: String,
    connection: LxSyncConnection,
    ledger: LxAutoLedger,
    onUpdate: (LxSessionUpdate) -> Unit,
): Unit = coroutineScope {
    var server = connection.snapshot
    var warning = ledger.activate(serverId, server)
    val wakes = Channel<Unit>(Channel.CONFLATED)
    val watcher = launch { ledger.mutations.collect { wakes.send(Unit) } }
    try {
        suspend fun applyIncoming(event: LxIncomingDelta) {
            val next = applyLxDelta(server, event.action)
            warning = ledger.project(next)
            server = next
            event.complete()
        }
        while (true) {
            // Finish all already-received peer changes before building a local precondition.
            while (true) {
                val message = connection.incoming.tryReceive()
                message.exceptionOrNull()?.let { throw it }
                val event = message.getOrNull() ?: break
                applyIncoming(event)
            }
            val pending = ledger.next()
            val decision = pending?.let { planLxDelta(server, it.action, it.expected) }
            when (decision) {
                is LxDecision.Send -> {
                    connection.sendDelta(decision.action)
                    val next = applyLxDelta(server, decision.action)
                    warning = ledger.project(next, completed = pending.sequence)
                    server = next
                    onUpdate(LxSessionUpdate(warning ?: "歌单正在自动同步"))
                    continue
                }
                LxDecision.Done -> {
                    warning = ledger.project(server, completed = pending.sequence)
                    continue
                }
                is LxDecision.Conflict -> onUpdate(LxSessionUpdate(decision.text, pending.sequence))
                null -> onUpdate(LxSessionUpdate(warning ?: "歌单已同步，连接期间自动更新"))
            }
            select<Unit> {
                connection.incoming.onReceive { applyIncoming(it) }
                wakes.onReceive { }
            }
        }
    } finally {
        watcher.cancel()
        wakes.close()
    }
}
