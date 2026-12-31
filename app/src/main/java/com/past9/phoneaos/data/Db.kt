package com.past9.phoneaos.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject

/** One row in the chat the user sees. `kind` decides how it renders. */
@androidx.compose.runtime.Immutable
@Entity(tableName = "chat_items")
data class ChatItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** user | agent | activity | helper | question | notice (and "branch", from old builds: still loaded, never drawn) */
    val kind: String,
    val text: String,
    /** Free JSON: tool name, status, options, chosen answer... */
    val meta: String = "{}",
    val createdAt: Long = System.currentTimeMillis(),
) {
    @Ignore @Volatile private var parsed: JSONObject? = null

    /**
     * [meta], parsed once and kept with the row; empty when it is not JSON. To READ only: it is shared, so a change is made
     * on a JSONObject of its own. The feed parses it off the UI thread before a screen sees the row (data/ChatFeed.kt), and
     * hands the same row over again while it has not changed. Every screen used to parse it for itself, several times a row
     * and on the UI thread, which is what the freeze of 29 Dec 2026 was waiting in.
     */
    val json: JSONObject get() = parsed ?: (runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()).also { parsed = it }
}

/** One provider-neutral message of the model's own transcript (JSON of agent.Msg). */
@Entity(tableName = "turns")
data class TurnRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thread: String = "main",
    val json: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "memories")
data class MemoryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    /** fact | preference | person | decision | how-to | event */
    val kind: String = "fact",
    val topics: String = "",
    val pinned: Boolean = false,
    /** agent | user */
    val source: String = "agent",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "goals")
data class GoalRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val why: String = "",
    /** open | achieved | dropped */
    val status: String = "open",
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "tasks")
data class TaskRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goalId: Long? = null,
    val title: String,
    val notes: String = "",
    /** todo | doing | done | blocked */
    val status: String = "todo",
    val dueAt: Long? = null,
    /** user = on the person's to-do list; agent = the agent's own working steps. */
    val owner: String = "user",
    /** Why it is blocked and what would unblock it. */
    val blocker: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** A workflow: WHEN (a time or an event) + WHAT (a prompt the agent runs). */
@Entity(tableName = "triggers")
data class TriggerRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** at | daily | interval | email | notification */
    val kind: String,
    /** at: ISO time; daily: "HH:mm"; interval: minutes; email: gmail search query; notification: "pkg|keyword" */
    val spec: String,
    val prompt: String,
    val enabled: Boolean = true,
    val lastRunAt: Long? = null,
    val lastResult: String = "",
    /** event triggers remember what they already saw (e.g. newest Gmail message id) */
    val cursor: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/** A phone notification from an app the user allowed the agent to read. */
@Entity(tableName = "notifications")
data class NotificationRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val postedAt: Long = System.currentTimeMillis(),
)

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notifications ORDER BY postedAt DESC LIMIT :limit") fun recent(limit: Int = 200): Flow<List<NotificationRow>>
    @Query("SELECT * FROM notifications WHERE postedAt > :since ORDER BY postedAt DESC LIMIT :limit") suspend fun since(since: Long, limit: Int = 300): List<NotificationRow>
    @Insert suspend fun insert(n: NotificationRow): Long
    @Query("DELETE FROM notifications WHERE postedAt < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM notifications WHERE pkg = :pkg") suspend fun forget(pkg: String)
    @Query("SELECT COUNT(*) FROM notifications WHERE pkg = :pkg AND title = :title AND text = :text AND postedAt > :since") suspend fun dupes(pkg: String, title: String, text: String, since: Long): Int
}

private const val TAIL = "SELECT * FROM chat_items WHERE id >= COALESCE((SELECT MIN(id) FROM (SELECT id FROM chat_items ORDER BY id DESC LIMIT :limit)), 0) " +
    "OR kind IN ('question', 'approval') OR (kind = 'helper' AND (meta LIKE '%\"state\":\"working\"%' OR meta LIKE '%\"state\":\"interrupted\"%')) ORDER BY id"

@Dao
interface ChatDao {
    /**
     * EVERY row, read again on every change. Only for tests: a linked phone's copy of the main chat grows by hundreds of
     * rows a day, and following it whole froze the app while he typed (30 Dec 2026, ChatFeed.kt). The app reads [tail].
     */
    @Query("SELECT * FROM chat_items ORDER BY id") fun all(): Flow<List<ChatItem>>
    /**
     * The newest [limit] rows, plus the few older ones a screen still needs wherever they are: the cards (Needs you and
     * Approvals list them) and the helpers that say they are at work. In order.
     */
    @Query(TAIL) fun tail(limit: Int): Flow<List<ChatItem>>
    /** [tail], once. */
    @Query(TAIL) suspend fun latest(limit: Int): List<ChatItem>
    /** How many rows there are from [id] on: how far back a chat has to reach to hold that row. */
    @Query("SELECT COUNT(*) FROM chat_items WHERE id >= :id") suspend fun countFrom(id: Long): Int
    /** The message whose turn a row before [id] belongs to: who a cut-off turn was for (ChatFeed). */
    @Query("SELECT * FROM chat_items WHERE id < :id AND kind = 'user' ORDER BY id DESC LIMIT 1") suspend fun userBefore(id: Long): ChatItem?
    /** One stretch of the chat after [after], for a job that has to look at every row without holding them all. */
    @Query("SELECT * FROM chat_items WHERE id > :after ORDER BY id LIMIT :limit") suspend fun pageAfter(after: Long, limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'helper' ORDER BY id") suspend fun helperRows(): List<ChatItem>
    /** The helpers' own steps (a step of the main agent has no helper in its meta). */
    @Query("SELECT * FROM chat_items WHERE kind = 'activity' AND meta LIKE '%\"helper\"%' ORDER BY id DESC LIMIT :limit") suspend fun helperSteps(limit: Int = 1000): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE createdAt > :since AND kind IN ('user', 'agent', 'voice', 'helper') ORDER BY id") suspend fun talkSince(since: Long): List<ChatItem>
    @Insert suspend fun insert(item: ChatItem): Long
    @Update suspend fun update(item: ChatItem)
    @Query("SELECT * FROM chat_items WHERE id = :id") suspend fun get(id: Long): ChatItem?
    /** The newest user message whose meta matches [like] (an instant-send take's message, found by its recording id). */
    @Query("SELECT * FROM chat_items WHERE kind = 'user' AND meta LIKE :like ORDER BY id DESC LIMIT 1") suspend fun byMeta(like: String): ChatItem?
    @Query("DELETE FROM chat_items") suspend fun clear()
    @Query("DELETE FROM chat_items WHERE id = :id") suspend fun delete(id: Long)
    /** How many messages the user sent at or after [since] (a share waits for its message to be stored). */
    @Query("SELECT COUNT(*) FROM chat_items WHERE kind = 'user' AND createdAt >= :since") suspend fun userSince(since: Long): Int
    /** The last few lines of the conversation, without loading the whole chat. */
    @Query("SELECT * FROM chat_items WHERE kind IN ('user', 'agent') ORDER BY id DESC LIMIT :limit") suspend fun recentTalk(limit: Int): List<ChatItem>
    @Query("SELECT COUNT(*) FROM chat_items WHERE kind = 'helper' AND (meta LIKE '%\"state\":\"working\"%' OR meta LIKE '%\"state\":\"interrupted\"%')") suspend fun workingHelpers(): Int
    /** The helper rows that still say working, so the phone can write back the ones whose computer went away (HelperLive). */
    @Query("SELECT * FROM chat_items WHERE kind = 'helper' AND meta LIKE '%\"state\":\"working\"%'") suspend fun workingHelperRows(): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'question' AND createdAt >= :since ORDER BY id DESC LIMIT 30") suspend fun questionsSince(since: Long): List<ChatItem>

    @Query("SELECT * FROM turns WHERE thread = :thread ORDER BY id DESC LIMIT :limit") suspend fun recentTurns(thread: String, limit: Int): List<TurnRow>
    @Insert suspend fun insertTurn(t: TurnRow): Long
    /** The newest message of a thread, grown in place (a note he sent mid-turn joins the message it rode in on). */
    @Query("UPDATE turns SET json = :json WHERE id = (SELECT MAX(id) FROM turns WHERE thread = :thread)") suspend fun replaceLastTurn(thread: String, json: String)
    @Query("DELETE FROM turns WHERE thread = :thread") suspend fun clearTurns(thread: String)
    @Query("DELETE FROM turns WHERE thread LIKE 'branch-%'") suspend fun clearBranchTurns()
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY pinned DESC, updatedAt DESC") fun all(): Flow<List<MemoryRow>>
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC") suspend fun list(): List<MemoryRow>
    @Query("SELECT * FROM memories WHERE pinned = 1 ORDER BY updatedAt DESC") suspend fun pinned(): List<MemoryRow>
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun get(id: Long): MemoryRow?
    @Query("SELECT * FROM memories WHERE lower(title) = lower(:title) LIMIT 1") suspend fun byTitle(title: String): MemoryRow?
    @Insert suspend fun insert(m: MemoryRow): Long
    @Update suspend fun update(m: MemoryRow)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM goals ORDER BY status = 'open' DESC, createdAt DESC") fun goals(): Flow<List<GoalRow>>
    @Query("SELECT * FROM tasks ORDER BY status = 'done', createdAt DESC") fun tasks(): Flow<List<TaskRow>>
    @Query("SELECT * FROM goals WHERE status = 'open'") suspend fun openGoals(): List<GoalRow>
    @Query("SELECT * FROM tasks WHERE status != 'done' ORDER BY createdAt") suspend fun openTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks ORDER BY createdAt") suspend fun allTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE goalId = :goalId") suspend fun tasksFor(goalId: Long): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun task(id: Long): TaskRow?
    @Query("SELECT * FROM goals WHERE id = :id") suspend fun goal(id: Long): GoalRow?
    @Insert suspend fun insertGoal(g: GoalRow): Long
    @Insert suspend fun insertTask(t: TaskRow): Long
    @Update suspend fun updateGoal(g: GoalRow)
    @Update suspend fun updateTask(t: TaskRow)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: Long)
    @Query("DELETE FROM goals WHERE id = :id") suspend fun deleteGoal(id: Long)
}

@Dao
interface TriggerDao {
    @Query("SELECT * FROM triggers ORDER BY createdAt DESC") fun all(): Flow<List<TriggerRow>>
    @Query("SELECT * FROM triggers") suspend fun list(): List<TriggerRow>
    @Query("SELECT * FROM triggers WHERE id = :id") suspend fun get(id: Long): TriggerRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(t: TriggerRow): Long
    @Query("DELETE FROM triggers WHERE id = :id") suspend fun delete(id: Long)
}

@Database(
    entities = [ChatItem::class, TurnRow::class, MemoryRow::class, GoalRow::class, TaskRow::class, TriggerRow::class, NotificationRow::class, PersonRow::class, PersonLogRow::class],
    version = 3,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    abstract fun chat(): ChatDao
    abstract fun memory(): MemoryDao
    abstract fun tasks(): TaskDao
    abstract fun triggers(): TriggerDao
    abstract fun notifications(): NotificationDao
    abstract fun people(): PeopleDao

    companion object {
        fun open(context: Context): AppDb =
            // Pre-release: no installed users yet, so schema changes simply rebuild. Real migrations from 1.0.
            Room.databaseBuilder(context, AppDb::class.java, "agent.db").fallbackToDestructiveMigration(true).build()
        fun inMemory(context: Context): AppDb =
            Room.inMemoryDatabaseBuilder(context, AppDb::class.java).allowMainThreadQueries().build()
    }
}
