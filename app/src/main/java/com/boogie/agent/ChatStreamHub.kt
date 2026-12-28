package com.boogie.agent

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

enum class HubStreamStatus {
    RUNNING,
    COMPLETED,
    CANCELED,
    FAILED
}

data class HubStreamState(
    val sessionId: String,
    val status: HubStreamStatus = HubStreamStatus.RUNNING,
    val header: String = "Niobi • думаю...",
    val snapshot: String = "",
    val userDisplayPrompt: String = "",
    val attachments: List<ChatAttachment> = emptyList(),
    val result: DirectChatResult? = null,
    val savedMessageId: String = "",
    val detailedLogs: String = "",
    val replaceLastReport: Boolean = false
)

object ChatStreamHub {

    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val flows = ConcurrentHashMap<String, MutableStateFlow<HubStreamState>>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val saveOnCancelByJob = ConcurrentHashMap<Job, Boolean>()
    private val cancelLock = Any()

    private fun formatCleanModel(providerName: String, rawModel: String): String {
        val m = rawModel.trim()
        val p = providerName.trim()
        if (m.isEmpty()) return ""
        return if (p.isNotEmpty() && m.startsWith("$p/", ignoreCase = true)) {
            m.substring(p.length + 1).trim()
        } else {
            m
        }
    }

    fun getStreamFlow(sessionId: String): StateFlow<HubStreamState>? =
        flows[sessionId]?.asStateFlow()

    fun isRunning(sessionId: String): Boolean =
        flows[sessionId]?.value?.status == HubStreamStatus.RUNNING

    fun startStream(
        appContext: Context,
        sessionId: String,
        priorHistory: List<ChatMessage>,
        promptForModel: String,
        userDisplayPrompt: String,
        attachments: List<ChatAttachment>,
        initialHeader: String = "Niobi • думаю...",
        replaceLastReport: Boolean = false,
        includeModelInHeader: Boolean = false
    ): StateFlow<HubStreamState> {
        val ctx = appContext.applicationContext
        cancel(sessionId, savePartial = false)

        val stateFlow = MutableStateFlow(
            HubStreamState(
                sessionId = sessionId,
                status = HubStreamStatus.RUNNING,
                header = initialHeader,
                snapshot = "",
                userDisplayPrompt = userDisplayPrompt,
                attachments = attachments,
                replaceLastReport = replaceLastReport
            )
        )
        flows[sessionId] = stateFlow
        NiobiEventBus.emit(
            NiobiLogTag.UI,
            "Стрим чата запущен ($initialHeader)",
            "session=${sessionId.take(8)} • ${userDisplayPrompt.take(140)}"
        )

        var lastSnap = ""
        val job = hubScope.launch {
            try {
                val res = GeminiChatClient.streamReply(
                    context = ctx,
                    prefs = PrefsManager(ctx),
                    history = priorHistory,
                    userPrompt = promptForModel,
                    attachments = attachments
                ) { snap ->
                    lastSnap = snap
                    val cur = stateFlow.value
                    if (cur.status == HubStreamStatus.RUNNING) {
                        stateFlow.value = cur.copy(snapshot = snap)
                    }
                }

                val cleanModel = formatCleanModel(res.providerName, res.modelUsed)
                val header = when {
                    res.isError -> "Ошибка ${res.providerName}"
                    includeModelInHeader && cleanModel.isNotBlank() -> "${res.providerName} • $cleanModel"
                    else -> res.providerName
                }
                val finalReply = res.reply.ifBlank { lastSnap }
                val savedMsg = withContext(NonCancellable) {
                    val m = if (replaceLastReport) {
                        ChatHistoryStore.replaceLastAgentReport(
                            context = ctx,
                            sessionId = sessionId,
                            header = header,
                            body = finalReply,
                            detailedLogs = res.detailedLogs,
                            attachments = res.generatedAttachments,
                            modelUsed = res.modelUsed,
                            latencyMs = res.latencyMs,
                            isFallback = res.isFallback,
                            searchQueries = res.searchQueries
                        )
                    } else {
                        ChatHistoryStore.appendAgentReport(
                            context = ctx,
                            sessionId = sessionId,
                            header = header,
                            body = finalReply,
                            detailedLogs = res.detailedLogs,
                            attachments = res.generatedAttachments,
                            modelUsed = res.modelUsed,
                            latencyMs = res.latencyMs,
                            isFallback = res.isFallback,
                            searchQueries = res.searchQueries
                        )
                    }
                    AgentState.notifyHistoryChanged()
                    m
                }

                val readyLabel = if (cleanModel.isNotBlank()) "${res.providerName}/$cleanModel" else res.providerName
                NiobiEventBus.emit(
                    if (res.isError) NiobiLogTag.ERR else NiobiLogTag.API,
                    if (res.isError) "Чат ошибка: ${res.providerName}" else "Ответ готов: $readyLabel (${res.latencyMs} мс)"
                )
                stateFlow.value = stateFlow.value.copy(
                    status = HubStreamStatus.COMPLETED,
                    header = header,
                    snapshot = finalReply,
                    result = res,
                    savedMessageId = savedMsg?.id.orEmpty(),
                    detailedLogs = res.detailedLogs
                )
                ChatNotificationManager.notifyGenerationFinishedIfBackground(
                    context = ctx,
                    sessionId = sessionId,
                    isError = res.isError,
                    header = header,
                    replyText = finalReply
                )
            } catch (_: CancellationException) {
                val curJob = coroutineContext[Job]
                val shouldSave = if (curJob != null) saveOnCancelByJob.remove(curJob) ?: false else false
                NiobiEventBus.emit(NiobiLogTag.UI, "Стрим чата остановлен (savePartial=$shouldSave)")
                if (shouldSave) {
                    val partial = lastSnap
                        .replace(CloudRevealController.BREATHE_MARK_STR, "")
                        .replace(CloudRevealController.DOTS_MARK_STR, "")
                        .trim()
                    val isOnlyStatus = partial == "Ищу в интернете…" || partial == "•••"
                    val hasRealPartial = partial.isNotEmpty() && !isOnlyStatus
                    val stoppedBody = if (hasRealPartial) {
                        "$partial\n\n(остановлено)"
                    } else {
                        "(Генерация остановлена)"
                    }
                    val liveLogs = GeminiChatClient.getLiveLogSnapshot()
                    val stopHeader = stateFlow.value.header.substringBefore(" • ").trim().ifBlank { "Niobi" }
                    val savedMsg = withContext(NonCancellable) {
                        val m = if (replaceLastReport) {
                            ChatHistoryStore.replaceLastAgentReport(
                                context = ctx,
                                sessionId = sessionId,
                                header = stopHeader,
                                body = stoppedBody,
                                detailedLogs = liveLogs
                            )
                        } else {
                            ChatHistoryStore.appendAgentReport(
                                context = ctx,
                                sessionId = sessionId,
                                header = stopHeader,
                                body = stoppedBody,
                                detailedLogs = liveLogs
                            )
                        }
                        AgentState.notifyHistoryChanged()
                        m
                    }
                    stateFlow.value = stateFlow.value.copy(
                        status = HubStreamStatus.CANCELED,
                        snapshot = stoppedBody,
                        savedMessageId = savedMsg?.id.orEmpty(),
                        detailedLogs = liveLogs
                    )
                } else {
                    stateFlow.value = stateFlow.value.copy(
                        status = HubStreamStatus.CANCELED,
                        snapshot = ""
                    )
                }
            } catch (t: Throwable) {
                val errBody = "Ошибка при генерации ответа: ${t.message ?: t.javaClass.simpleName}"
                NiobiEventBus.emit(NiobiLogTag.ERR, errBody)
                val liveLogs = GeminiChatClient.getLiveLogSnapshot()
                val savedMsg = withContext(NonCancellable) {
                    val m = if (replaceLastReport) {
                        ChatHistoryStore.replaceLastAgentReport(
                            context = ctx,
                            sessionId = sessionId,
                            header = "Ошибка",
                            body = errBody,
                            detailedLogs = liveLogs
                        )
                    } else {
                        ChatHistoryStore.appendAgentReport(
                            context = ctx,
                            sessionId = sessionId,
                            header = "Ошибка",
                            body = errBody,
                            detailedLogs = liveLogs
                        )
                    }
                    AgentState.notifyHistoryChanged()
                    m
                }
                stateFlow.value = stateFlow.value.copy(
                    status = HubStreamStatus.FAILED,
                    header = "Ошибка",
                    snapshot = errBody,
                    savedMessageId = savedMsg?.id.orEmpty(),
                    detailedLogs = liveLogs
                )
                ChatNotificationManager.notifyGenerationFinishedIfBackground(
                    context = ctx,
                    sessionId = sessionId,
                    isError = true,
                    header = "Ошибка",
                    replyText = errBody
                )
            } finally {
                val currentJob = coroutineContext[Job]
                synchronized(cancelLock) {
                    if (currentJob != null) {
                        if (jobs[sessionId] === currentJob) {
                            jobs.remove(sessionId)
                        }
                        saveOnCancelByJob.remove(currentJob)
                    }
                }
                hubScope.launch {
                    delay(30_000L)
                    if (flows[sessionId] === stateFlow && stateFlow.value.status != HubStreamStatus.RUNNING) {
                        flows.remove(sessionId)
                    }
                }
            }
        }
        synchronized(cancelLock) {
            jobs[sessionId] = job
        }
        return stateFlow.asStateFlow()
    }

    fun cancel(sessionId: String, savePartial: Boolean = false) {
        val job: Job?
        val shouldCancelNet: Boolean
        synchronized(cancelLock) {
            job = jobs.remove(sessionId)
            if (job != null) {
                saveOnCancelByJob[job] = savePartial
            }
            shouldCancelNet = job != null && savePartial && jobs.isEmpty()
        }
        if (job == null) return
        job.cancel()
        if (shouldCancelNet) {
            GeminiChatClient.cancelActiveChatRequests()
        }
    }
}
