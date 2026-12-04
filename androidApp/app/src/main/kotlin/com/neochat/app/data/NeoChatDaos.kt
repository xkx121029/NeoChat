package com.neochat.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.SkipQueryVerification
import kotlinx.coroutines.flow.Flow

/** 会话列表与软删。排序键与 DDL 的 `idx_conv_list` 一致；没有消息的会话按创建时间排。 */
// Room @Dao：一个方法一条 SQL，拆开要在 @Database 里复制 dao 提供者并让事务跨接口
@Suppress("TooManyFunctions")
@Dao
internal interface ConversationDao {

    /** 列表默认视图：只出未归档的会话。 */
    @Query(
        "SELECT * FROM conversation WHERE deleted_at IS NULL AND archived = 0 " +
            "ORDER BY pinned DESC, COALESCE(last_message_at, created_at) DESC, id DESC",
    )
    fun observeAlive(): Flow<List<ConversationEntity>>

    /** "已归档"入口：归档时间不单独落列，先按最后活动时间倒序。 */
    @Query(
        "SELECT * FROM conversation WHERE deleted_at IS NULL AND archived = 1 " +
            "ORDER BY COALESCE(last_message_at, created_at) DESC, id DESC",
    )
    fun observeArchived(): Flow<List<ConversationEntity>>

    @Query(
        "SELECT * FROM conversation WHERE deleted_at IS NULL AND archived = 0 " +
            "ORDER BY pinned DESC, COALESCE(last_message_at, created_at) DESC, id DESC LIMIT 1",
    )
    suspend fun mostRecent(): ConversationEntity?

    @Query("SELECT * FROM conversation WHERE id = :id AND deleted_at IS NULL")
    suspend fun find(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ConversationEntity)

    @Query(
        "UPDATE conversation SET last_message_at = MAX(COALESCE(last_message_at, 0), :at), " +
            "message_count = message_count + :delta, updated_at = :at, " +
            "active_leaf_message_id = COALESCE(:leaf, active_leaf_message_id), " +
            "rev = :rev, sync_version = sync_version + 1 WHERE id = :id",
    )
    suspend fun touch(id: String, at: Long, delta: Long, leaf: String?, rev: String)

    /** 软删之后重算这一行的计数与活跃叶；`leaf` 为 null 表示整段分支都没了。 */
    @Query(
        "UPDATE conversation SET " +
            "active_leaf_message_id = :leaf, " +
            "last_message_at = (SELECT MAX(created_at) FROM message WHERE conversation_id = :id " +
                "AND deleted_at IS NULL), " +
            "message_count = (SELECT COUNT(*) FROM message WHERE conversation_id = :id " +
                "AND deleted_at IS NULL), " +
            "updated_at = :at, rev = :rev, sync_version = sync_version + 1 WHERE id = :id",
    )
    suspend fun retouchAfterDelete(id: String, leaf: String?, at: Long, rev: String)

    @Query(
        "UPDATE conversation SET title = :title, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND title_auto = 1",
    )
    suspend fun retitleIfAuto(id: String, title: String, at: Long, rev: String)

    @Query(
        "UPDATE conversation SET archived = :archived, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun setArchived(id: String, archived: Boolean, at: Long, rev: String)

    @Query(
        "UPDATE conversation SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun softDelete(id: String, at: Long, rev: String)

    /** 导出用：所有未删除的会话（含已归档），按创建时间正序。 */
    @Query("SELECT * FROM conversation WHERE deleted_at IS NULL ORDER BY created_at ASC")
    suspend fun listAlive(): List<ConversationEntity>

    /** 设置页"清空会话"：一次性给所有未删除的会话打 `deleted_at`，返回行数。 */
    @Query(
        "UPDATE conversation SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE deleted_at IS NULL",
    )
    suspend fun softDeleteAll(at: Long, rev: String): Int
}

/** 消息树：`parent_id` + `sibling_index` 决定分支，`status` 的四种取值见 DDL。 */
// Room @Dao：一个方法一条 SQL，拆开要在 @Database 里复制 dao 提供者并让事务跨接口
@Suppress("TooManyFunctions")
@Dao
internal interface MessageDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: MessageEntity)

    @Query(
        "SELECT * FROM message WHERE conversation_id = :conversationId AND deleted_at IS NULL " +
            "ORDER BY created_at ASC, sibling_index ASC",
    )
    suspend fun listForConversation(conversationId: String): List<MessageEntity>

    @Query(
        "SELECT COUNT(*) FROM message WHERE conversation_id = :conversationId " +
            "AND parent_id IS :parentId AND deleted_at IS NULL",
    )
    suspend fun siblingCount(conversationId: String, parentId: String?): Long

    @Query(
        "UPDATE message SET status = :status, finish_reason = :finishReason, error_json = :errorJson, " +
            "updated_at = :at, rev = :rev, sync_version = sync_version + 1 WHERE id = :id",
    )
    // @Query 参数必须与 SQL 占位符一一对应，合并成对象就得改 SQL 与 schema 契约
    @Suppress("LongParameterList")
    suspend fun settle(id: String, status: String, finishReason: String?, errorJson: String?, at: Long, rev: String)

    @Query("""
        WITH RECURSIVE subtree(id) AS (
            SELECT id FROM message WHERE id = :id AND deleted_at IS NULL
            UNION ALL
            SELECT m.id FROM message m JOIN subtree s ON m.parent_id = s.id WHERE m.deleted_at IS NULL
        )
        SELECT id FROM subtree
    """)
    suspend fun subtreeIds(id: String): List<String>

    @Query("SELECT * FROM message WHERE id = :id")
    suspend fun find(id: String): MessageEntity?

    @Query(
        "UPDATE message SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id IN (:ids) AND deleted_at IS NULL",
    )
    suspend fun softDelete(ids: List<String>, at: Long, rev: String): Int

    /** FTS 维护契约（`v1.sql`）：只有活着的消息参与索引，软删同时清行。虚表 Room 校验不了。 */
    @SkipQueryVerification
    @Query("DELETE FROM message_fts WHERE message_id IN (:ids)")
    suspend fun deleteSearchRows(ids: List<String>): Int

    /** 一个 text part 一行；正文更新时先删旧行再插新行（同一事务内）。 */
    @SkipQueryVerification
    @Query(
        "INSERT INTO message_fts(text, message_id, conversation_id, part_index) " +
            "VALUES (:text, :messageId, :conversationId, :partIndex)",
    )
    suspend fun insertSearchRow(text: String, messageId: String, conversationId: String, partIndex: Long)

    @SkipQueryVerification
    @Query("DELETE FROM message_fts WHERE message_id = :messageId AND part_index = :partIndex")
    suspend fun deleteSearchRow(messageId: String, partIndex: Long)

    /** 量 FTS5 虚表是否建起来了：自带 SQLite 上恒有，宿主 JVM 单测的平台 SQLite 上没有。 */
    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'message_fts'")
    suspend fun searchTableCount(): Int

    @SkipQueryVerification
    @Query(
        "SELECT message_id AS messageId, conversation_id AS conversationId, part_index AS partIndex, " +
            "snippet(message_fts, 0, '[', ']', '…', 12) AS snippet FROM message_fts " +
            "WHERE message_fts MATCH :expression ORDER BY message_id ASC, part_index ASC",
    )
    suspend fun search(expression: String): List<SearchHitEntity>

    /** 进程被杀留下的 `streaming` 行；下次启动扫成 `aborted`，已收到的正文不动。 */
    @Query(
        "UPDATE message SET status = 'aborted', updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE status = 'streaming'",
    )
    suspend fun abortStreaming(at: Long, rev: String): Int

    /** 设置页"清空会话"：消息与它的会话一起打 `deleted_at`，返回被标记的行数。 */
    @Query(
        "UPDATE message SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE deleted_at IS NULL",
    )
    suspend fun softDeleteAll(at: Long, rev: String): Int

    /** 清空会话时全文索引整表清空：索引只覆盖活着消息，此时一条都不剩。 */
    @SkipQueryVerification
    @Query("DELETE FROM message_fts")
    suspend fun clearSearchRows(): Int
}

/** part 是流式落盘的最小单位：每个 delta 直接追加到 `body`。 */
@Dao
internal interface MessagePartDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: MessagePartEntity)

    @Query("UPDATE message_part SET body = COALESCE(body, '') || :delta, updated_at = :at WHERE id = :id")
    suspend fun append(id: String, delta: String, at: Long)

    @Query(
        "SELECT p.* FROM message_part p JOIN message m ON m.id = p.message_id " +
            "WHERE m.conversation_id = :conversationId AND m.deleted_at IS NULL " +
            "ORDER BY p.created_at ASC, p.part_index ASC",
    )
    suspend fun listForConversation(conversationId: String): List<MessagePartEntity>

    /** FTS 行的定位信息：写正文前用它拿到 message_id / conversation_id / part_index。 */
    @Query(
        "SELECT p.message_id AS messageId, m.conversation_id AS conversationId, " +
            "p.part_index AS partIndex, p.kind AS kind, p.body AS body " +
            "FROM message_part p JOIN message m ON m.id = p.message_id WHERE p.id = :id",
    )
    suspend fun indexPath(id: String): PartIndexEntity?
}

/** 用量只追加不更新；本期不做统计界面，先保证数据在。 */
@Dao
internal interface UsageRecordDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: UsageRecordEntity)

    @Query("SELECT * FROM usage_record WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    suspend fun listForConversation(conversationId: String): List<UsageRecordEntity>
}

/** 运行时设置页（`sync.device_id`、`ui.theme_mode`、当前模型）。 */
@Dao
internal interface AppSettingDao {

    @Query("SELECT value_json FROM app_setting WHERE key = :key")
    suspend fun value(key: String): String?

    /** 设置页与顶栏要随写入即时更新，所以读侧也给 Flow。 */
    @Query("SELECT value_json FROM app_setting WHERE key = :key")
    fun observe(key: String): Flow<String?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: AppSettingEntity)
}

/** provider / model / provider_key 三张表：设置页的增删改与顶栏模型切换都走这里。 */
// Room @Dao：一个方法一条 SQL，拆开要在 @Database 里复制 dao 提供者并让事务跨接口
@Suppress("TooManyFunctions")
@Dao
internal interface ProviderDao {

    @Query("SELECT * FROM provider WHERE deleted_at IS NULL ORDER BY sort_order ASC, created_at ASC")
    fun observeAlive(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM model WHERE deleted_at IS NULL ORDER BY created_at ASC, id ASC")
    fun observeModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM provider_key WHERE deleted_at IS NULL")
    fun observeKeys(): Flow<List<ProviderKeyEntity>>

    /** 建表取 id 前判断"表里有没有 provider"（含已删除，避免每次启动重复灌旧配置）。 */
    @Query("SELECT COUNT(*) FROM provider")
    suspend fun countAll(): Long

    @Query("SELECT * FROM provider WHERE id = :id AND deleted_at IS NULL")
    suspend fun findProvider(id: String): ProviderEntity?

    @Query("SELECT * FROM model WHERE id = :id AND deleted_at IS NULL")
    suspend fun findModel(id: String): ModelEntity?

    @Query(
        "SELECT * FROM model WHERE provider_id = :providerId AND deleted_at IS NULL " +
            "ORDER BY created_at ASC, id ASC LIMIT 1",
    )
    suspend fun firstModel(providerId: String): ModelEntity?

    @Query(
        "SELECT * FROM provider_key WHERE provider_id = :providerId AND deleted_at IS NULL " +
            "ORDER BY created_at ASC LIMIT 1",
    )
    suspend fun findKey(providerId: String): ProviderKeyEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProvider(entity: ProviderEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertKey(entity: ProviderKeyEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertModel(entity: ModelEntity)

    @Query(
        "UPDATE provider SET name = :name, protocol = :protocol, base_url = :baseUrl, " +
            "updated_at = :at, rev = :rev, sync_version = sync_version + 1 " +
            "WHERE id = :id AND deleted_at IS NULL",
    )
    // @Query 参数必须与 SQL 占位符一一对应，合并成对象就得改 SQL 与 schema 契约
    @Suppress("LongParameterList")
    suspend fun updateProvider(
        id: String,
        name: String,
        protocol: String,
        baseUrl: String,
        at: Long,
        rev: String,
    )

    @Query(
        "UPDATE model SET model_key = :modelKey, display_name = :displayName, " +
            "updated_at = :at, rev = :rev, sync_version = sync_version + 1 " +
            "WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun updateModel(id: String, modelKey: String, displayName: String, at: Long, rev: String)

    @Query(
        "UPDATE model SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun softDeleteModel(id: String, at: Long, rev: String)

    @Query(
        "UPDATE model SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE provider_id = :providerId AND deleted_at IS NULL",
    )
    suspend fun softDeleteModelsOf(providerId: String, at: Long, rev: String)

    @Query(
        "UPDATE provider SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun softDeleteProvider(id: String, at: Long, rev: String)

    @Query(
        "UPDATE provider_key SET deleted_at = :at, updated_at = :at " +
            "WHERE provider_id = :providerId AND deleted_at IS NULL",
    )
    suspend fun softDeleteKeysOf(providerId: String, at: Long)
}

/**
 * 用户自建提示词：内置库随 APK 打包在 assets 里（只读），这张表只存用户新建/改过的行。
 * 软删走 `deleted_at`，与 DDL 的部分索引 `idx_prompt_category` 的口径一致。
 */
@Dao
internal interface PromptTemplateDao {

    @Query("SELECT * FROM prompt_template WHERE deleted_at IS NULL ORDER BY sort_order ASC, created_at DESC")
    fun observeAlive(): Flow<List<PromptTemplateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PromptTemplateEntity)

    @Query(
        "UPDATE prompt_template SET deleted_at = :at, updated_at = :at, rev = :rev, " +
            "sync_version = sync_version + 1 WHERE id = :id AND deleted_at IS NULL",
    )
    suspend fun softDelete(id: String, at: Long, rev: String)
}

/** `message_fts` 的一行查询结果（列名来自查询别名，Room 按名字映射，不是实体表）。 */
internal data class SearchHitEntity(
    val messageId: String,
    val conversationId: String,
    val partIndex: Long,
    val snippet: String,
)

/** `message_part` 上写 FTS 行需要的定位信息与当前正文。 */
internal data class PartIndexEntity(
    val messageId: String,
    val conversationId: String,
    val partIndex: Long,
    val kind: String,
    val body: String?,
)

/**
 * `attachment` / `message_attachment` 两张表。`sha256` 是内容去重键（DDL 里唯一约束），
 * `ref_count` 是引用计数：删会话时只减引用，被别的消息共用的附件不跟着消失。
 */
@Dao
internal interface AttachmentDao {

    @Query("SELECT * FROM attachment WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findBySha256(sha256: String): AttachmentEntity?

    @Query("SELECT COUNT(*) FROM attachment")
    suspend fun countAll(): Long

    @Query("SELECT COUNT(*) FROM message_attachment")
    suspend fun countLinks(): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AttachmentEntity)

    /** 复活一条曾被软删的同内容附件：字节仍在原路径，只清 `deleted_at` 并加一次引用。 */
    @Query("UPDATE attachment SET deleted_at = NULL, ref_count = ref_count + 1 WHERE id = :id")
    suspend fun revive(id: String)

    @Query("UPDATE attachment SET ref_count = ref_count + 1 WHERE id = :id")
    suspend fun countReference(id: String)

    /** 同一 (message, attachment, part_index) 只认一次；返回 -1 表示这行本来就有。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(entity: MessageAttachmentEntity): Long

    @Query(
        "SELECT a.* FROM attachment a JOIN message_attachment ma ON ma.attachment_id = a.id " +
            "WHERE ma.message_id = :messageId ORDER BY ma.part_index ASC",
    )
    suspend fun listForMessage(messageId: String): List<AttachmentEntity>

    @Query(
        "SELECT ma.message_id AS messageId, a.id AS id, a.sha256 AS sha256, a.size_bytes AS sizeBytes, " +
            "a.mime AS mime, a.kind AS kind, a.local_path AS localPath, a.page_count AS pageCount, " +
            "a.extracted_text AS extractedText FROM attachment a " +
            "JOIN message_attachment ma ON ma.attachment_id = a.id " +
            "JOIN message m ON m.id = ma.message_id " +
            "WHERE m.conversation_id = :conversationId AND m.deleted_at IS NULL " +
            "ORDER BY ma.message_id ASC, ma.part_index ASC",
    )
    suspend fun listForConversation(conversationId: String): List<AttachmentRow>
}

/** 会话内附件投影：带 `messageId`，读回消息时按它分组挂回去。 */
internal data class AttachmentRow(
    val messageId: String,
    val id: String,
    val sha256: String,
    val sizeBytes: Long,
    val mime: String,
    val kind: String,
    val localPath: String,
    val pageCount: Long?,
    val extractedText: String?,
)
