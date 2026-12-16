package com.lxpure.music.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class LxAutoStatus(
    val address: String = "",
    val configured: Boolean = false,
    val connecting: Boolean = false,
    val detail: String = "填写服务地址和连接码后，歌单与收藏将自动同步。",
    val conflict: Long? = null
)

internal class LxAutoSync(
    private val ledger: LxAutoLedger, private val devices: DesktopDeviceStore,
    private val clients: LxSyncClient = LxSyncClient(),
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableStatus = MutableStateFlow(LxAutoStatus())
    val status = mutableStatus.asStateFlow()
    val queued = ledger.count
    // The desktop tray keeps the connection alive without keeping the UI mounted.
    private var foreground = true
    private var selected: LxSyncDevice? = null
    private var pairing: Job? = null
    private var worker: Job? = null

    init {
        scope.launch {
            val saved = try { withContext(Dispatchers.IO) { devices.load() } }
            catch (_: Exception) {
                mutableStatus.value = LxAutoStatus(detail = "无法读取本机配对，未修改安全存储。")
                return@launch
            }
            if (saved != null && selected == null && pairing?.isActive != true) {
                selected = saved
                mutableStatus.value = LxAutoStatus(saved.address, configured = true, detail = "正在准备同步")
                restart()
            }
        }
    }

    fun foreground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        restart()
    }

    fun connect(address: String, code: String) {
        if (pairing?.isActive == true) return
        val previous = selected
        val oldWorker = worker
        worker = null
        pairing = scope.launch {
            oldWorker?.cancelAndJoin()
            mutableStatus.value = LxAutoStatus(address, previous != null, true, "正在连接洛雪同步服务…")
            try {
                val normalized = clients.normalizeAddress(address).toString()
                if (previous != null && previous.address != normalized) {
                    throw LxSyncException("更换服务器前请先断开原配对。")
                }
                val next = clients.pair(address, code.trim(), previous)
                if (previous != null && previous.serverId != next.serverId) {
                    throw LxSyncException("服务器身份变了，请先断开本机配对。")
                }
                withContext(Dispatchers.IO) { devices.save(next) }
                selected = next
                mutableStatus.value = LxAutoStatus(next.address, configured = true, connecting = true, detail = "正在自动同步歌单…")
                restart()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableStatus.value = LxAutoStatus(address, previous != null,
                    detail = error.userMessage("无法配对，请检查地址、网络或连接码。"))
            }
        }
    }

    fun discardConflict(sequence: Long) {
        scope.launch { ledger.discard(sequence) }
    }

    fun disconnect() {
        scope.launch {
            pairing?.cancelAndJoin()
            pairing = null
            worker?.cancelAndJoin()
            worker = null
            try {
                withContext(Dispatchers.IO) { devices.forget() }
                ledger.disconnect()
                selected = null
                mutableStatus.value = LxAutoStatus(detail = "已断开同步。本机和服务器现有歌单不变。")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableStatus.value = mutableStatus.value.copy(connecting = false,
                    detail = "未能完整清除本地配对，请重试。")
            }
        }
    }

    override fun close() { scope.cancel() }

    private fun restart() {
        val prior = worker
        worker = null
        if (!foreground) {
            prior?.cancel()
            selected?.let {
                mutableStatus.value = LxAutoStatus(it.address, configured = true,
                    detail = "应用回到前台时会自动同步；离线修改会保留。")
            }
            return
        }
        val current = selected ?: return
        worker = scope.launch(Dispatchers.Default) {
            prior?.cancelAndJoin()
            var backoff = 1000L
            while (true) {
                val opening = (System.nanoTime() / 1_000_000L)
                try {
                    mutableStatus.value = LxAutoStatus(current.address, configured = true, connecting = true,
                        detail = "正在连接并读取歌单…")
                    clients.open(current, liveUpdates = true).use { connection ->
                        runLxAutoSession(current.serverId, connection, ledger) { update ->
                            mutableStatus.value = LxAutoStatus(current.address, configured = true,
                                detail = update.detail, conflict = update.conflict)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if ((System.nanoTime() / 1_000_000L) - opening > 30_000L) backoff = 1000L
                    mutableStatus.value = LxAutoStatus(current.address, configured = true,
                        detail = error.userMessage("暂时连不上服务器，本地修改已保留。") + " 将自动重连。")
                    delay(backoff)
                    backoff = (backoff * 2L).coerceAtMost(30_000L)
                }
            }
        }
    }
}

private fun Exception.userMessage(fallback: String): String =
    if (this is LxSyncException) message ?: fallback else fallback
