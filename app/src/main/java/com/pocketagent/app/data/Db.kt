package com.pocketagent.app.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chats", indices = [Index("projectName")])
data class ChatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectName: String,
    val title: String,
    val providerId: String? = null,
    val model: String? = null,
    val mode: String = "agent",            // ask | plan | agent
    val summary: String? = null,           // compacted context
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val background: Boolean = false,   // queued background task
    val taskState: String? = null,         // queued | running | done | failed | stopped
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,       // v1.2: pinned in the drawer
    @ColumnInfo(defaultValue = "medium") val effort: String = "medium", // v1.3: low | medium | high | extra | max (llm.Effort)
)

@Entity(
    tableName = "messages",
    indices = [Index("chatId")],
    foreignKeys = [ForeignKey(entity = ChatEntity::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: Long,
    val role: String,                      // user | assistant | tool | system(note)
    val content: String,
    val toolCallsJson: String? = null,     // assistant: List<ToolCall>
    val toolCallId: String? = null,        // tool
    val toolName: String? = null,          // tool
    val toolArgs: String? = null,          // tool
    val changeJson: String? = null,        // tool: FileChange
    val changeStatus: String? = null,      // pending | accepted | rejected
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val compacted: Boolean = false,
    val isError: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val extraContext: String? = null,      // user: resolved @-mentions / attached text files (sent to the model, hidden in UI)
    val attachmentsJson: String? = null,   // user: List<Attachment>
    @ColumnInfo(defaultValue = "0") val hasCheckpoint: Boolean = false,
)

@Entity(tableName = "terminal", indices = [Index("projectName")])
data class TerminalEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectName: String,
    val command: String,
    val cwd: String,
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val error: String? = null,
    val source: String = "user",           // user | agent | diagnostics
    val running: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0,
)

/**
 * v1.4 batch 2: full-text index over messages.content (FTS4, external content = `messages`, kept in sync by Room's
 * triggers). Used by session search (the `session_search` tool and the chat-list search box).
 */
@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_fts")
data class MessageFts(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowid: Long,
    val content: String,
)

/** One session-search hit: a message of a chat whose text matched, with a short highlighted snippet. */
data class SessionHit(
    val chatId: Long,
    val messageId: Long,
    val role: String,
    val title: String,
    val projectName: String,
    val snippet: String,
    val createdAt: Long,
)

/** v1.2: per-project settings kept outside the project folder (so they are never committed). */
@Entity(tableName = "project_settings")
data class ProjectSettingsEntity(
    @PrimaryKey val projectName: String,
    val githubAccount: String? = null,     // login of the GitHub account used for clone/push/API; null → default account
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats WHERE projectName = :project ORDER BY updatedAt DESC")
    fun chatsFor(project: String): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats WHERE id = :id")
    fun chatFlow(id: Long): Flow<ChatEntity?>

    @Query("SELECT * FROM chats WHERE id = :id")
    suspend fun chat(id: Long): ChatEntity?

    @Insert suspend fun insertChat(c: ChatEntity): Long
    @Update suspend fun updateChat(c: ChatEntity)
    @Query("DELETE FROM chats WHERE id = :id") suspend fun deleteChat(id: Long)
    @Query("DELETE FROM chats WHERE projectName = :project") suspend fun deleteChatsFor(project: String)

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id ASC")
    fun messagesFlow(chatId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id ASC")
    suspend fun messages(chatId: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun message(id: Long): MessageEntity?

    @Insert suspend fun insertMessage(m: MessageEntity): Long
    @Update suspend fun updateMessage(m: MessageEntity)

    @Query("UPDATE messages SET compacted = 1 WHERE chatId = :chatId AND id < :beforeId")
    suspend fun markCompacted(chatId: Long, beforeId: Long)

    @Query("UPDATE messages SET compacted = 0 WHERE chatId = :chatId")
    suspend fun uncompactAll(chatId: Long)

    @Query("SELECT * FROM chats WHERE background = 1 ORDER BY updatedAt DESC")
    fun backgroundChats(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats WHERE taskState = :state ORDER BY id ASC")
    suspend fun chatsInState(state: String): List<ChatEntity>

    @Query("UPDATE chats SET taskState = :state WHERE id = :id")
    suspend fun setTaskState(id: Long, state: String?)

    @Query("UPDATE chats SET title = :title WHERE id = :id")
    suspend fun rename(id: Long, title: String)

    @Query("SELECT * FROM chats WHERE projectName = :project ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestChat(project: String): ChatEntity?

    @Query("SELECT * FROM chats WHERE projectName != :general AND background = 0 ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestProjectChat(general: String): ChatEntity?

    @Query("UPDATE chats SET effort = :effort WHERE id = :id")
    suspend fun setEffort(id: Long, effort: String)

    @Query("UPDATE chats SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE chats SET projectName = :project, updatedAt = :now WHERE id = :id")
    suspend fun moveToProject(id: Long, project: String, now: Long = System.currentTimeMillis())

    /** Chats of [project] whose title or user/assistant message text contains the LIKE pattern [pattern] (escape char '\\'). */
    @Query("SELECT * FROM chats WHERE projectName = :project AND (title LIKE :pattern ESCAPE '\\' OR id IN " +
        "(SELECT chatId FROM messages WHERE role IN ('user','assistant') AND content LIKE :pattern ESCAPE '\\')) ORDER BY updatedAt DESC")
    fun searchChats(project: String, pattern: String): Flow<List<ChatEntity>>

    /** v1.4: session search — FTS4 MATCH over user/assistant messages of every chat ([SESSION_SEARCH_SQL]). */
    @Query(AppDatabase.SESSION_SEARCH_SQL)
    suspend fun searchSessions(match: String, project: String?, excludeChat: Long, limit: Int): List<SessionHit>

    /** v1.4: chat-list search — chats of [project] whose title contains [pattern] (LIKE) or whose messages match [match] (FTS). */
    @Query("SELECT * FROM chats WHERE projectName = :project AND (title LIKE :pattern ESCAPE '\\' OR id IN " +
        "(SELECT m.chatId FROM messages m JOIN messages_fts ON messages_fts.rowid = m.id WHERE messages_fts MATCH :match AND m.role IN ('user','assistant'))) ORDER BY updatedAt DESC")
    fun searchChatsFts(project: String, pattern: String, match: String): Flow<List<ChatEntity>>

    @Query(AppDatabase.SESSION_SEARCH_SQL)
    fun searchSessionsFlow(match: String, project: String?, excludeChat: Long, limit: Int): Flow<List<SessionHit>>

    @Query("SELECT * FROM chats WHERE projectName = :project AND id != :exclude ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun otherChats(project: String, exclude: Long, limit: Int = 50): List<ChatEntity>

    @Query("SELECT * FROM terminal WHERE projectName = :project ORDER BY id DESC LIMIT :limit")
    suspend fun lastTerminal(project: String, limit: Int): List<TerminalEntry>

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteMessage(id: Long)

    @Query("DELETE FROM messages WHERE chatId = :chatId AND id > :afterId")
    suspend fun deleteMessagesAfter(chatId: Long, afterId: Long)

    // per-project settings
    @Query("SELECT * FROM project_settings WHERE projectName = :project")
    fun projectSettingsFlow(project: String): Flow<ProjectSettingsEntity?>
    @Query("SELECT githubAccount FROM project_settings WHERE projectName = :project")
    suspend fun projectGithubAccount(project: String): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertProjectSettings(e: ProjectSettingsEntity)
    @Query("DELETE FROM project_settings WHERE projectName = :project") suspend fun deleteProjectSettings(project: String)
    @Query("UPDATE project_settings SET githubAccount = NULL WHERE githubAccount = :login COLLATE NOCASE") suspend fun clearGithubAccount(login: String)

    // terminal
    @Query("SELECT * FROM terminal WHERE projectName = :project ORDER BY id DESC LIMIT 200")
    fun terminalFor(project: String): Flow<List<TerminalEntry>>
    @Insert suspend fun insertTerminal(e: TerminalEntry): Long
    @Update suspend fun updateTerminal(e: TerminalEntry)
    @Query("DELETE FROM terminal WHERE projectName = :project") suspend fun clearTerminal(project: String)
}

@Database(entities = [ChatEntity::class, MessageEntity::class, TerminalEntry::class, ProjectSettingsEntity::class, MessageFts::class], version = 6, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    companion object {
        const val TERMINAL_SQL = "CREATE TABLE IF NOT EXISTS `terminal` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectName` TEXT NOT NULL, `command` TEXT NOT NULL, `cwd` TEXT NOT NULL, `stdout` TEXT NOT NULL, `stderr` TEXT NOT NULL, `exitCode` INTEGER, `error` TEXT, `source` TEXT NOT NULL, `running` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL)"

        /** v0.1 → v1.0: keeps existing chats. SQL mirrors schemas/2.json exactly. */
        val MIGRATION_1_2_SQL = listOf(
            "ALTER TABLE `chats` ADD COLUMN `background` INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE `chats` ADD COLUMN `taskState` TEXT",
            "ALTER TABLE `messages` ADD COLUMN `extraContext` TEXT",
            "ALTER TABLE `messages` ADD COLUMN `attachmentsJson` TEXT",
            "ALTER TABLE `messages` ADD COLUMN `hasCheckpoint` INTEGER NOT NULL DEFAULT 0",
            TERMINAL_SQL,
            "CREATE INDEX IF NOT EXISTS `index_terminal_projectName` ON `terminal` (`projectName`)",
        )
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { MIGRATION_1_2_SQL.forEach { db.execSQL(it) } }
        }
        /** v1.1 → v1.2: chats.pinned. SQL mirrors schemas/3.json (checked by MigrationTest). */
        val MIGRATION_2_3_SQL = listOf("ALTER TABLE `chats` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { MIGRATION_2_3_SQL.forEach { db.execSQL(it) } }
        }

        /** v1.2 part 2: project_settings (per-project GitHub account). SQL mirrors schemas/4.json (checked by MigrationTest). */
        val MIGRATION_3_4_SQL = listOf("CREATE TABLE IF NOT EXISTS `project_settings` (`projectName` TEXT NOT NULL, `githubAccount` TEXT, PRIMARY KEY(`projectName`))")
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { MIGRATION_3_4_SQL.forEach { db.execSQL(it) } }
        }

        /** v1.3: chats.effort (default Medium for existing chats). SQL mirrors schemas/5.json (checked by MigrationTest). */
        val MIGRATION_4_5_SQL = listOf("ALTER TABLE `chats` ADD COLUMN `effort` TEXT NOT NULL DEFAULT 'medium'")
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { MIGRATION_4_5_SQL.forEach { db.execSQL(it) } }
        }

        /**
         * v1.4 batch 2: messages_fts (FTS4 over messages.content, external content) + Room's sync triggers, then a rebuild
         * so existing messages are searchable. SQL mirrors schemas/6.json (checked by MigrationTest).
         */
        val MIGRATION_5_6_SQL = listOf(
            "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(`content` TEXT NOT NULL, content=`messages`)",
            "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_BEFORE_UPDATE BEFORE UPDATE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
            "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_BEFORE_DELETE BEFORE DELETE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
            "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_AFTER_UPDATE AFTER UPDATE ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END",
            "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_AFTER_INSERT AFTER INSERT ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END",
            "INSERT INTO `messages_fts`(`messages_fts`) VALUES ('rebuild')",
        )
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { MIGRATION_5_6_SQL.forEach { db.execSQL(it) } }
        }

        /**
         * Session search: user/assistant messages matching the FTS query [match], newest first, optionally limited to one
         * project (:project NULL = all) and leaving out one chat (the one asking). Snippet marks hits with « ».
         */
        const val SESSION_SEARCH_SQL = "SELECT m.chatId AS chatId, m.id AS messageId, m.role AS role, c.title AS title, c.projectName AS projectName, " +
            "snippet(messages_fts, '«', '»', '…', -1, 12) AS snippet, m.createdAt AS createdAt " +
            "FROM messages_fts JOIN messages m ON m.id = messages_fts.rowid JOIN chats c ON c.id = m.chatId " +
            "WHERE messages_fts MATCH :match AND m.role IN ('user','assistant') AND (:project IS NULL OR c.projectName = :project) AND m.chatId != :excludeChat " +
            "ORDER BY m.createdAt DESC LIMIT :limit"

        /** Escapes a user search term for a LIKE pattern with ESCAPE '\\' and wraps it in %…%. */
        fun likePattern(term: String): String = "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"


        fun build(context: Context) = Room.databaseBuilder(context, AppDatabase::class.java, "pocketagent.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()
    }
}

/**
 * A file attached to a user message, stored as JSON in messages.attachmentsJson (no Room schema change).
 * v1.2 adds [size] (bytes, 0 = unknown for v1.0/v1.1 rows), [width]/[height] (images, 0 = unknown).
 */
@kotlinx.serialization.Serializable
data class Attachment(val name: String, val mime: String, val path: String, val size: Long = 0, val width: Int = 0, val height: Int = 0)
