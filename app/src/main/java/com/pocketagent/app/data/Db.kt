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

@Database(entities = [ChatEntity::class, MessageEntity::class, TerminalEntry::class, ProjectSettingsEntity::class], version = 5, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    companion object {
        /** v0.1 → v1.0: keeps existing chats. SQL mirrors schemas/2.json exactly. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `chats` ADD COLUMN `background` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `chats` ADD COLUMN `taskState` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `extraContext` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentsJson` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `hasCheckpoint` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(TERMINAL_SQL)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_terminal_projectName` ON `terminal` (`projectName`)")
            }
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

        /** Escapes a user search term for a LIKE pattern with ESCAPE '\\' and wraps it in %…%. */
        fun likePattern(term: String): String = "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

        const val TERMINAL_SQL = "CREATE TABLE IF NOT EXISTS `terminal` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectName` TEXT NOT NULL, `command` TEXT NOT NULL, `cwd` TEXT NOT NULL, `stdout` TEXT NOT NULL, `stderr` TEXT NOT NULL, `exitCode` INTEGER, `error` TEXT, `source` TEXT NOT NULL, `running` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL)"

        fun build(context: Context) = Room.databaseBuilder(context, AppDatabase::class.java, "pocketagent.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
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
