package com.neochat.app.chat

import com.neochat.app.attachment.AttachmentDraft
import com.neochat.app.attachment.AttachmentFiles
import com.neochat.app.attachment.AttachmentIntake
import com.neochat.app.attachment.IntakeOutcome
import com.neochat.app.attachment.AttachmentKind
import com.neochat.app.data.ChatStore
import com.neochat.app.data.StoredAttachment
import com.neochat.app.data.ConversationSummary
import com.neochat.app.data.StoredRole
import com.neochat.app.data.StoredStatus
import com.neochat.app.data.TurnRefs
import com.neochat.app.data.UsageRecordDraft
import com.neochat.app.prompt.NoPromptCatalog
import com.neochat.app.prompt.PromptCatalog
import com.neochat.app.prompt.PromptCategory
import com.neochat.app.prompt.PromptClock
import com.neochat.app.prompt.PromptEnvironment
import com.neochat.app.prompt.PromptSettings
import com.neochat.app.prompt.PromptTemplate
import com.neochat.app.prompt.PromptVariable
import com.neochat.app.prompt.PromptVariableValues
import com.neochat.app.prompt.PromptVariables
import com.neochat.protocol.FinishReason
import com.neochat.protocol.Json
import com.neochat.protocol.StreamEvent
import com.neochat.protocol.UsageCounts
import com.neochat.protocol.errors.ErrorMapper
import com.neochat.protocol.errors.ProviderFacts
import com.neochat.protocol.request.AttachmentBytes
import com.neochat.protocol.request.ChatRequest
import com.neochat.protocol.request.ChatRole
import com.neochat.protocol.request.MessagePart
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.neochat.protocol.request.ChatMessage as RequestMessage

/**
 * 单向数据流的一端：界面只读 [state] 与 [conversations]、只发意图；状态推进全部落在
 * [ChatStateMachine]，请求生命周期留在这里，落盘交给 [ChatStore]。
 *
 * 落盘与请求是两条线：`beginTurn` 先写库（拿到 db id），随后每个流事件先追加 part 再更新界面；
 * 界面上的消息 id 是进程内短 id，`databaseIds` 负责映射到库里的 UUIDv7。
 */
// 整屏唯一 VM：动作、副作用、落盘与错误对象在这里汇合；构造参数多是为了可测的默认值注入，包成参数对象不减少耦合
@Suppress("TooManyFunctions", "LongParameterList")
public class ChatViewModel(
    private val engine: ChatEngine,
    private val provider: ProviderConfigStore,
    private val store: ChatStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val catalog: ModelCatalog = ModelCatalog(),
    private val prompts: PromptCatalog = NoPromptCatalog,
    private val environment: PromptEnvironment = PromptEnvironment(),
    private val intake: AttachmentIntake = AttachmentIntake(AttachmentFiles(File(""))),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    private val machine: ChatStateMachine = ChatStateMachine()
    private val mutableState: MutableStateFlow<ChatUiState> = MutableStateFlow(machine.state)
    private val mutableConversations: MutableStateFlow<List<ConversationSummary>> =
        MutableStateFlow(emptyList())
    private val mutableArchived: MutableStateFlow<List<ConversationSummary>> = MutableStateFlow(emptyList())
    private val mutableModels: MutableStateFlow<ModelListState> = MutableStateFlow(ModelListState())
    private val mutableCurrency: MutableStateFlow<DisplayCurrency> = MutableStateFlow(DisplayCurrency.USD)
    private val mutablePromptSettings: MutableStateFlow<PromptSettings> = MutableStateFlow(PromptSettings.Default)
    private val mutableTemplates: MutableStateFlow<List<PromptTemplate>> = MutableStateFlow(emptyList())

    public val state: StateFlow<ChatUiState> = mutableState.asStateFlow()

    public val conversations: StateFlow<List<ConversationSummary>> = mutableConversations.asStateFlow()

    /** "已归档"入口：`conversation.archived = 1` 的那些会话。 */
    public val archivedConversations: StateFlow<List<ConversationSummary>> = mutableArchived.asStateFlow()

    /** 模型选择器的清单（内置回退）与加载态。 */
    public val models: StateFlow<ModelListState> = mutableModels.asStateFlow()

    /** 用量行的显示货币。 */
    public val currency: StateFlow<DisplayCurrency> = mutableCurrency.asStateFlow()

    /** 新会话首条请求的注入开关与默认提示词（设置面板读写）。 */
    public val promptSettings: StateFlow<PromptSettings> = mutablePromptSettings.asStateFlow()

    /** 内置 + 用户自建的提示词，"/" 面板的数据源。 */
    public val promptTemplates: StateFlow<List<PromptTemplate>> = mutableTemplates.asStateFlow()

    /** `attachment.id` → 落盘信息：协议层要 base64 时按它读文件。 */
    private val linked: MutableMap<String, ChatAttachmentUi> = mutableMapOf()
    private val uploads: MutableMap<Long, Job> = mutableMapOf()

    /**
     * 已落盘的图片字节（按相对路径，最多 32 MiB，先进先出淘汰）。发送时协议层要 base64，
     * 有缓存就不必在主线程读 10 MiB 的文件；被淘汰的与历史会话里的图回落到磁盘读。
     */
    private val cachedBytes: MutableMap<String, ByteArray> = LinkedHashMap()
    private var cachedSize: Long = 0L

    private var activeRun: ChatRun? = null
    private var activeTurn: TurnRefs? = null
    private var generation: Long = 0
    private var conversationId: String? = null
    private val databaseIds: MutableMap<Long, String> = mutableMapOf()

    init {
        scope.launch { store.conversations().collect { mutableConversations.value = it } }
        scope.launch { store.archivedConversations().collect { mutableArchived.value = it } }
        scope.launch { runCatching { prompts.settings() }.getOrNull()?.let { mutablePromptSettings.value = it } }
        scope.launch { runCatching { prompts.prompts().collect { mutableTemplates.value = it } } }
        scope.launch { restoreLast() }
    }

    public fun startSession() {
        publish(machine.startSession())
    }

    public fun updateDraft(text: String) {
        publish(machine.updateDraft(text))
    }

    public fun submit() {
        val submission = machine.submit(provider.config.model) ?: return
        publish(machine.state)
        val messages = machine.state.messages
        val assistantLocalId = messages.last().id
        val userLocalId = messages[messages.size - 2].id
        detach()
        val token = generation
        scope.launch {
            val turn = beginTurn(submission) ?: return@launch
            databaseIds[userLocalId] = turn.userMessageId
            databaseIds[assistantLocalId] = turn.assistantMessageId
            if (token != generation) return@launch
            val bound = submission.attachments.mapIndexed { index, attachment ->
                attachment.copy(dbId = turn.attachmentIds.getOrNull(index))
            }
            bound.forEach { attachment -> attachment.dbId?.let { linked[it] = attachment } }
            publish(machine.bindAttachments(userLocalId, turn.attachmentIds))
            activeTurn = turn
            startStream(submission, bound, token)
        }
    }

    /**
     * 输入栏选中一个文件：先挂一枚"读数中"的 chip，再在后台判类型、比上限、算 sha256、落盘。
     * PDF 逐页抽文本，进度回灌到 chip 上；用户删掉 chip 就取消抽取。
     */
    public fun attach(name: String, mime: String?, bytes: ByteArray) {
        val localId = machine.newAttachmentId()
        publish(
            machine.addPending(
                ChatAttachmentUi(
                    id = localId,
                    sha256 = "",
                    name = name,
                    mime = mime.orEmpty(),
                    kind = AttachmentKind.OTHER,
                    sizeBytes = bytes.size.toLong(),
                    localPath = "",
                    status = AttachmentStatus.READING,
                ),
            ),
        )
        uploads[localId] = scope.launch {
            val outcome = withContext(io) {
                intake.ingest(name, mime, bytes) { page, total ->
                    scope.launch { publish(machine.updatePending(localId) { chip -> chip.extracting(page, total) }) }
                }
            }
            uploads.remove(localId)
            if (outcome is IntakeOutcome.Accepted && outcome.draft.kind == AttachmentKind.IMAGE) {
                rememberBytes(outcome.draft.localPath, bytes)
            }
            publish(complete(localId, outcome))
        }
    }

    /** 删掉一枚 chip：抽取中的一并取消，落盘文件留着（同 sha256 的下次直接复用）。 */
    public fun removeAttachment(id: Long) {
        uploads.remove(id)?.cancel()
        publish(machine.removePending(id))
    }

    public fun retry() {
        val submission = machine.retry(provider.config.model) ?: return
        publish(machine.state)
        val messages = machine.state.messages
        val assistantLocalId = messages.last().id
        val parentLocalId = messages.dropLast(1).lastOrNull { it.role == MessageRole.USER }?.id
        detach()
        val token = generation
        scope.launch {
            val turn = beginRetry(parentLocalId) ?: return@launch
            databaseIds[assistantLocalId] = turn.assistantMessageId
            if (token != generation) return@launch
            activeTurn = turn
            startStream(submission, submission.attachments, token)
        }
    }

    public fun stop() {
        if (!machine.state.isBusy) return
        detach()
        publish(machine.requestCancel())
    }

    /**
     * 长按菜单"重新生成"：同父新兄弟分支。库里挂在新助手消息上的 `parent_id` 就是被重开那条
     * 回复回答的用户消息，因此旧回复不会被覆盖。
     */
    public fun regenerate(messageId: Long) {
        val submission = machine.regenerate(messageId, provider.config.model) ?: return
        publish(machine.state)
        val messages = machine.state.messages
        val assistantLocalId = messages.last().id
        val parentLocalId = messages[messages.size - 2].id
        detach()
        val token = generation
        scope.launch {
            val turn = beginRetry(parentLocalId) ?: return@launch
            databaseIds[assistantLocalId] = turn.assistantMessageId
            if (token != generation) return@launch
            activeTurn = turn
            startStream(submission, submission.attachments, token)
        }
    }

    /** 长按菜单"删除"：先撤界面，再写 `deleted_at`（含分支、FTS 与活跃叶，见落盘层）。 */
    public fun deleteMessage(messageId: Long) {
        val target = machine.state.messages.firstOrNull { it.id == messageId } ?: return
        if (target.streaming) return
        val databaseId = databaseIds[messageId]
        val removed = machine.state.messages
            .dropWhile { it.id != messageId }
            .map { it.id }
        publish(machine.deleteMessage(messageId))
        removed.forEach(databaseIds::remove)
        if (databaseId == null) return
        scope.launch { runCatching { store.softDeleteMessage(databaseId) } }
    }

    /** 顶栏"新对话"：上一条空会话直接复用，避免列表里堆一串没说话的会话。 */
    public fun startNewConversation() {
        detach()
        publish(machine.reset())
        scope.launch {
            val current = conversationId
            val reusable = mutableConversations.value.any { it.id == current && it.messageCount == 0L }
            if (!reusable) {
                conversationId = runCatching { store.createConversation() }.getOrNull()
            }
            databaseIds.clear()
            publish(machine.startSession())
        }
    }

    /** 从列表点开一个历史会话：取消在飞的请求，读回活跃分支。 */
    public fun openConversation(id: String) {
        detach()
        publish(machine.reset())
        scope.launch { showConversation(id) }
    }

    /**
     * 归档当前会话等于把它从工作区收起来：和删除一样先撤界面、再开一段空白会话，
     * 区别只是库里 `archived=1`，消息与全文索引都留着。
     */
    public fun archiveConversation(id: String) {
        scope.launch {
            runCatching { store.archiveConversation(id) }
            if (id != conversationId) return@launch
            detach()
            conversationId = null
            databaseIds.clear()
            publish(machine.reset())
        }
    }

    public fun unarchiveConversation(id: String) {
        scope.launch { runCatching { store.unarchiveConversation(id) } }
    }

    public fun deleteConversation(id: String) {
        scope.launch {
            runCatching { store.deleteConversation(id) }
            if (id != conversationId) return@launch
            detach()
            conversationId = null
            databaseIds.clear()
            publish(machine.reset())
        }
    }

    /** 设置页"清空会话"：库里全部软删，界面回到空白会话。 */
    public fun clearAllConversations() {
        scope.launch {
            runCatching { store.clearAllConversations() }
            detach()
            conversationId = null
            databaseIds.clear()
            publish(machine.reset())
        }
    }

    public fun dismissError(messageId: Long) {
        publish(machine.dismissError(messageId))
    }

    /** 打开模型选择器时拉一次 `GET /models`；失败回退内置清单，不阻塞界面。 */
    public fun refreshModels() {
        mutableModels.value = mutableModels.value.copy(loading = true, failed = false)
        val baseUrl = provider.config.baseUrl
        val apiKey = provider.config.apiKey
        scope.launch { mutableModels.value = catalog.load(baseUrl, apiKey) }
    }

    /** 切换模型只改配置：下一次 [submit] 用它，已有回复的模型与单价不变。 */
    public fun selectModel(modelId: String) {
        val id = modelId.trim()
        if (id.isEmpty()) return
        provider.adopt(provider.config.copy(model = id))
    }

    public fun toggleCurrency() {
        mutableCurrency.value = when (mutableCurrency.value) {
            DisplayCurrency.USD -> DisplayCurrency.CNY
            DisplayCurrency.CNY -> DisplayCurrency.USD
        }
    }

    public fun close() {
        detach()
        engine.close()
        scope.cancel()
    }

    /**
     * 面板选中一条提示词：整段替换草稿并就地解析变量，`{{user_input}}` 处留给光标。
     * 返回没解析掉的变量，界面据此提示"哪些占位符原样留下了"。
     */
    public fun applyPrompt(template: PromptTemplate): List<PromptVariable> {
        val resolution = PromptVariables.resolve(template.body, variableValues(userInput = null))
        publish(machine.insertPrompt(resolution.text, resolution.caret))
        return resolution.unresolved
    }

    /** 输入 "/" 弹出面板后把那个斜杠清掉：面板不占草稿，取消时输入框是干净的。 */
    public fun clearDraft() {
        publish(machine.updateDraft(""))
    }

    /** 设置面板保存：先落内存（下一次发送立即生效），再写 `app_setting`。 */
    public fun updatePromptSettings(settings: PromptSettings) {
        mutablePromptSettings.value = settings
        scope.launch { runCatching { prompts.saveSettings(settings) } }
    }

    /** 新建用户提示词：写 Room 的 `prompt_template` 表，列表由数据层的 Flow 自动刷新。 */
    public fun createPrompt(title: String, category: PromptCategory, body: String) {
        if (title.isBlank() || body.isBlank()) return
        scope.launch { runCatching { prompts.saveUserPrompt(title.trim(), category, body) } }
    }

    public fun deletePrompt(id: String) {
        scope.launch { runCatching { prompts.deleteUserPrompt(id) } }
    }

    private suspend fun restoreLast() {
        val snapshot = runCatching { store.open() }.getOrNull() ?: return
        val id = snapshot.latestConversationId ?: return
        showConversation(id)
    }

    private suspend fun showConversation(id: String) {
        val stored = runCatching { store.loadMessages(id) }.getOrDefault(emptyList())
        conversationId = id
        databaseIds.clear()
        publish(
            machine.restore(
                stored.map { message ->
                    RestoredMessage(
                        role = if (message.role == StoredRole.USER) MessageRole.USER else MessageRole.ASSISTANT,
                        text = message.text,
                        reasoning = message.reasoning,
                        interrupted = message.status != StoredStatus.COMPLETE,
                        usage = message.usage,
                        model = message.model,
                        attachments = message.attachments.map { stored -> stored.toUi(machine.newAttachmentId()) },
                    )
                },
            ),
        )
        stored.forEachIndexed { index, message ->
            machine.state.messages.getOrNull(index)?.let { databaseIds[it.id] = message.id }
        }
    }

    // 落盘失败的任何 Throwable 都要转成 INTERNAL 错误对象，不能让异常穿到 UI 线程
    @Suppress("TooGenericExceptionCaught")
    private suspend fun beginTurn(submission: ChatSubmission): TurnRefs? = try {
        store.beginTurn(
            ensureConversation(),
            submission.text,
            provider.config.model,
            submission.attachments.map { it.toDraft() },
        )
    } catch (failure: Throwable) {
        publish(machine.failWithoutStream(ErrorMapper.internal(facts(), failure.toString())))
        null
    }

    // 落盘失败的任何 Throwable 都要转成 INTERNAL 错误对象，不能让异常穿到 UI 线程
    @Suppress("TooGenericExceptionCaught")
    private suspend fun beginRetry(parentLocalId: Long?): TurnRefs? = try {
        store.beginRetry(ensureConversation(), parentLocalId?.let { databaseIds[it] }, provider.config.model)
    } catch (failure: Throwable) {
        publish(machine.failWithoutStream(ErrorMapper.internal(facts(), failure.toString())))
        null
    }

    private suspend fun ensureConversation(): String =
        conversationId ?: store.createConversation().also { conversationId = it }

    private fun startStream(submission: ChatSubmission, current: List<ChatAttachmentUi>, token: Long) {
        val started = runCatching {
            engine.start(buildRequest(submission, current), ::attachmentBytes) { event -> onEvent(token, event) }
        }
        activeRun = started.getOrNull()
        started.exceptionOrNull()?.let { failure ->
            val error = ErrorMapper.internal(facts(), failure.toString())
            settleTurn(StoredStatus.FAILED, null, Json.write(error.toJson()))
            publish(machine.failWithoutStream(error))
        }
    }

    /** 协议层编码图片 part 时按 `attachment.id` 回调这里：读落盘字节并转 base64。 */
    private fun attachmentBytes(id: String): AttachmentBytes? {
        val attachment = linked[id] ?: return null
        val bytes = cachedBytes[attachment.localPath] ?: intake.readBytes(attachment.localPath) ?: return null
        return AttachmentBytes(mime = attachment.mime, base64 = BASE64.encodeToString(bytes))
    }

    /** 入缓存并淘汰最旧的，保证内存上限固定。 */
    private fun rememberBytes(localPath: String, bytes: ByteArray) {
        if (bytes.size > CACHE_LIMIT) return
        cachedSize -= cachedBytes.put(localPath, bytes)?.size?.toLong() ?: 0L
        cachedSize += bytes.size
        val iterator = cachedBytes.entries.iterator()
        while (cachedSize > CACHE_LIMIT && iterator.hasNext()) {
            cachedSize -= iterator.next().value.size
            iterator.remove()
        }
    }

    private fun complete(id: Long, outcome: IntakeOutcome): ChatUiState = when (outcome) {
        is IntakeOutcome.Accepted -> machine.updatePending(id) { chip -> chip.withDraft(outcome.draft) }
        is IntakeOutcome.Rejected -> machine.updatePending(id) { chip ->
            chip.copy(status = AttachmentStatus.FAILED, rejection = outcome.reason)
        }
    }

    private fun ChatAttachmentUi.extracting(page: Int, total: Int): ChatAttachmentUi =
        copy(status = AttachmentStatus.EXTRACTING, progress = page, total = total)

    private fun ChatAttachmentUi.withDraft(draft: AttachmentDraft): ChatAttachmentUi = copy(
        sha256 = draft.sha256,
        name = draft.name,
        mime = draft.mime,
        kind = draft.kind,
        sizeBytes = draft.sizeBytes,
        localPath = draft.localPath,
        text = draft.extractedText,
        pageCount = draft.pageCount,
        progress = draft.pageCount ?: progress,
        total = draft.pageCount ?: total,
        status = AttachmentStatus.READY,
    )

    /** 起新请求前先把上一路回调作废：`generation` 一变，旧句柄再送什么进来都被丢掉。 */
    private fun detach() {
        generation += 1
        activeRun?.cancel()
        activeRun = null
        settleTurn(StoredStatus.ABORTED, null, null)
    }

    private fun settleTurn(status: StoredStatus, finishReason: String?, errorJson: String?) {
        val turn = activeTurn ?: return
        activeTurn = null
        store.finish(turn, status, finishReason, errorJson)
    }

    private fun onEvent(token: Long, event: StreamEvent) {
        if (token != generation) return
        persist(event)
        scope.launch {
            if (token != generation) return@launch
            publish(machine.onStreamEvent(event))
            if (event is StreamEvent.Done || event is StreamEvent.Failed) activeRun = null
        }
    }

    private fun persist(event: StreamEvent) {
        val turn = activeTurn ?: return
        when (event) {
            is StreamEvent.Delta -> store.appendText(turn.textPartId, event.text)
            is StreamEvent.ReasoningDelta -> store.appendReasoning(turn.reasoningPartId, event.text)
            is StreamEvent.Usage -> store.recordUsage(
                conversationId = turn.conversationId,
                messageId = turn.assistantMessageId,
                draft = usageDraft(provider.config.model, event.counts),
            )
            is StreamEvent.Done -> {
                val aborted = event.finishReason == FinishReason.ABORTED_USER
                settleTurn(if (aborted) StoredStatus.ABORTED else StoredStatus.COMPLETE, event.finishReason.wire, null)
            }
            is StreamEvent.Failed -> settleTurn(StoredStatus.FAILED, null, Json.write(event.error.toJson()))
            is StreamEvent.ToolCallDelta, is StreamEvent.ToolCallEnd, is StreamEvent.Notice -> Unit
        }
    }

    /** 金额与单价快照在这里算：数据层只落盘，单价表只属于 chat 层。 */
    private fun usageDraft(model: String?, counts: UsageCounts): UsageRecordDraft {
        val price = ModelPrices.of(model)
        return UsageRecordDraft(
            modelId = model,
            counts = counts,
            costEstimate = price?.let { ModelPrices.estimate(it, counts) },
            priceSnapshotJson = price?.let(ModelPrices::snapshotJson),
        )
    }

    private fun buildRequest(submission: ChatSubmission, current: List<ChatAttachmentUi>): ChatRequest =
        ChatRequest(
            model = provider.config.model,
            system = firstTurnSystemPrompt(submission),
            messages = submission.history.mapIndexed { index, turn ->
                val attachments = if (index == submission.history.lastIndex) current else turn.attachments
                RequestMessage(
                    role = if (turn.role == MessageRole.USER) ChatRole.USER else ChatRole.ASSISTANT,
                    parts = partsOf(turn, attachments),
                )
            },
        )

    /**
     * 一轮的 part：正文 → 图片（`data_ref` 指向附件行，协议层拼 data URL）→ 文本类附件。
     * 文本类统一成"附件：文件名 + 正文"的 text part：OpenAI 兼容层不收 PDF 本体（`providers.md` §3.1）。
     */
    private fun partsOf(turn: ChatTurn, attachments: List<ChatAttachmentUi>): List<MessagePart> {
        val parts = ArrayList<MessagePart>(attachments.size + 1)
        if (turn.text.isNotBlank()) parts += MessagePart.Text(turn.text)
        attachments.forEach { attachment ->
            when (attachment.kind) {
                AttachmentKind.IMAGE -> attachment.dbId?.let { id ->
                    parts += MessagePart.Image(mime = attachment.mime, dataRef = id, detail = IMAGE_DETAIL)
                }
                AttachmentKind.PDF, AttachmentKind.TEXT, AttachmentKind.CODE, AttachmentKind.DOC -> {
                    attachment.text?.takeIf { it.isNotBlank() }?.let { text ->
                        parts += MessagePart.Text(ATTACHMENT_TEXT_HEADER.format(attachment.name) + text)
                    }
                }
                AttachmentKind.OTHER -> Unit
            }
        }
        return parts
    }

    private fun StoredAttachment.toUi(chipId: Long): ChatAttachmentUi = ChatAttachmentUi(
        id = chipId,
        sha256 = sha256,
        name = name,
        mime = mime,
        kind = kind,
        sizeBytes = sizeBytes,
        localPath = localPath,
        pageCount = pageCount,
        text = extractedText,
        dbId = id,
    ).also { ui -> ui.dbId?.let { id -> linked[id] = ui } }

    private fun ChatAttachmentUi.toDraft(): AttachmentDraft = AttachmentDraft(
        sha256 = sha256,
        name = name,
        mime = mime,
        kind = kind,
        sizeBytes = sizeBytes,
        localPath = localPath,
        pageCount = pageCount,
        extractedText = text,
    )

    /**
     * 新会话首条请求带系统提示：`history` 里只有一条用户消息就是开场（重试/重新生成同一条时同样成立，
     * 与第一次发出的请求保持一致）。开关关掉或默认提示词为空时返回 null，请求里就没有 system。
     */
    private fun firstTurnSystemPrompt(submission: ChatSubmission): String? {
        val firstTurn = submission.history.count { it.role == MessageRole.USER } <= 1
        val settings = mutablePromptSettings.value
        val body = settings.defaultBody.trim().takeIf { firstTurn && settings.autoApply }.orEmpty()
        if (body.isEmpty()) return null
        return PromptVariables.resolve(body, variableValues(userInput = null)).text.ifBlank { null }
    }

    private fun variableValues(userInput: String?): PromptVariableValues = PromptClock.values(
        now = environment.now(),
        zone = environment.zone(),
        locale = environment.locale(),
        model = provider.config.model,
        clipboard = runCatching { environment.clipboard.text() }.getOrNull(),
        userInput = userInput,
    )

    private companion object {
        /** OpenAI 的 `detail` 档位；`auto` 由端点按分辨率自己决定。 */
        const val IMAGE_DETAIL: String = "auto"

        /** 文本类附件在请求里的抬头；名字取自落盘文件名。 */
        const val ATTACHMENT_TEXT_HEADER: String = "附件：%s\n"

        val BASE64: java.util.Base64.Encoder = java.util.Base64.getEncoder()

        /** 图片字节缓存上限：32 MiB，够放几张原图而不至于把进程撑爆。 */
        const val CACHE_LIMIT: Long = 33_554_432L
    }

    private fun facts(): ProviderFacts = ProviderFacts(
        provider = ProviderConfigStore.PROVIDER_ID,
        model = provider.config.model,
    )

    private fun publish(next: ChatUiState) {
        mutableState.value = next.copy(conversationId = conversationId)
    }
}
