package com.pocketagent.app

import com.pocketagent.app.data.AppDatabase
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Checks the Room migration SQL against the exported schemas with a real SQLite (sqlite-jdbc):
 * a v2 database migrated with MIGRATION_2_3_SQL must have exactly the tables/columns/indices of a fresh v3 database,
 * and existing chats must survive (pinned = 0).
 */
class MigrationTest {
    private val schemaDir = File("schemas/com.pocketagent.app.data.AppDatabase").let { if (it.exists()) it else File("app/schemas/com.pocketagent.app.data.AppDatabase") }

    private fun create(version: Int): Connection {
        val c = DriverManager.getConnection("jdbc:sqlite::memory:")
        val db = Json.parseToJsonElement(File(schemaDir, "$version.json").readText()).jsonObject["database"]!!.jsonObject
        c.createStatement().use { st ->
            db["entities"]!!.jsonArray.forEach { e ->
                val t = e.jsonObject["tableName"]!!.jsonPrimitive.content
                st.execute(e.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", t))
                e.jsonObject["indices"]?.jsonArray?.forEach { i -> st.execute(i.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", t)) }
                // v1.4 batch 2: FTS entities carry Room's content-sync triggers
                e.jsonObject["contentSyncTriggers"]?.jsonArray?.forEach { tr -> st.execute(tr.jsonPrimitive.content) }
            }
        }
        return c
    }

    private fun describe(c: Connection): Map<String, Any> {
        val out = sortedMapOf<String, Any>()
        val tables = c.createStatement().use { st -> st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } } }
        tables.forEach { t ->
            out["table:$t"] = c.createStatement().use { st -> st.executeQuery("PRAGMA table_info(`$t`)").use { rs ->
                buildList { while (rs.next()) add(listOf(rs.getString("name"), rs.getString("type"), rs.getInt("notnull"), rs.getString("dflt_value"), rs.getInt("pk"))) }.sortedBy { it[0] as String }
            } }
            out["fk:$t"] = c.createStatement().use { st -> st.executeQuery("PRAGMA foreign_key_list(`$t`)").use { rs ->
                buildList { while (rs.next()) add(listOf(rs.getString("table"), rs.getString("from"), rs.getString("to"), rs.getString("on_delete"))) }
            } }
        }
        out["triggers"] = c.createStatement().use { st -> st.executeQuery("SELECT name, tbl_name, sql FROM sqlite_master WHERE type='trigger' ORDER BY name").use { rs ->
            buildList { while (rs.next()) add(rs.getString(1) + "@" + rs.getString(2) + ": " + rs.getString(3)) }
        } }
        out["indices"] = c.createStatement().use { st -> st.executeQuery("SELECT name, tbl_name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%' ORDER BY name").use { rs ->
            buildList { while (rs.next()) add(rs.getString(1) + "@" + rs.getString(2)) }
        } }
        return out
    }

    @Test fun migration2to3MatchesSchema3AndKeepsChats() {
        assertTrue("exported schema 3.json missing in $schemaDir", File(schemaDir, "3.json").exists())
        val old = create(2)
        old.createStatement().use { it.execute("INSERT INTO chats (projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt) VALUES ('__general__', 'سلام', 'ask', 0, 0, 1, 2)") }
        old.createStatement().use { st -> AppDatabase.MIGRATION_2_3_SQL.forEach { st.execute(it) } }
        val fresh = create(3)
        assertEquals(describe(fresh), describe(old))
        old.createStatement().use { st -> st.executeQuery("SELECT title, pinned FROM chats").use { rs ->
            assertTrue(rs.next()); assertEquals("سلام", rs.getString(1)); assertEquals(0, rs.getInt(2))
        } }
    }

    @Test fun schema3HasPinnedColumnWithDefault() {
        val json = File(schemaDir, "3.json").readText()
        val chats = Json.parseToJsonElement(json).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray.first { it.jsonObject["tableName"]!!.jsonPrimitive.content == "chats" }
        val pinned = chats.jsonObject["fields"]!!.jsonArray.first { it.jsonObject["columnName"]!!.jsonPrimitive.content == "pinned" }.jsonObject
        assertEquals("INTEGER", pinned["affinity"]!!.jsonPrimitive.content)
        assertEquals("0", pinned["defaultValue"]!!.jsonPrimitive.content)
        assertEquals(3, Json.parseToJsonElement(json).jsonObject["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
    }

    @Test fun migration3to4MatchesSchema4AndKeepsData() {
        assertTrue("exported schema 4.json missing in $schemaDir", File(schemaDir, "4.json").exists())
        val old = create(3)
        old.createStatement().use { it.execute("INSERT INTO chats (projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt, pinned) VALUES ('demo', 'سلام', 'agent', 0, 0, 1, 2, 1)") }
        old.createStatement().use { st -> AppDatabase.MIGRATION_3_4_SQL.forEach { st.execute(it) } }
        assertEquals(describe(create(4)), describe(old))
        old.createStatement().use { st ->
            st.executeQuery("SELECT title, pinned FROM chats").use { rs -> assertTrue(rs.next()); assertEquals("سلام", rs.getString(1)); assertEquals(1, rs.getInt(2)) }
            st.execute("INSERT INTO project_settings (projectName, githubAccount) VALUES ('demo', 'octocat')")
            st.executeQuery("SELECT githubAccount FROM project_settings WHERE projectName = 'demo'").use { rs -> assertTrue(rs.next()); assertEquals("octocat", rs.getString(1)) }
        }
    }

    @Test fun fullChain2to4() {
        val db = create(2)
        db.createStatement().use { st -> (AppDatabase.MIGRATION_2_3_SQL + AppDatabase.MIGRATION_3_4_SQL).forEach { st.execute(it) } }
        assertEquals(describe(create(4)), describe(db))
        assertEquals(4, Json.parseToJsonElement(File(schemaDir, "4.json").readText()).jsonObject["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
    }

    @Test fun migration4to5MatchesSchema5AndKeepsChats() {
        assertTrue("exported schema 5.json missing in $schemaDir", File(schemaDir, "5.json").exists())
        val old = create(4)
        old.createStatement().use { it.execute("INSERT INTO chats (projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt, pinned) VALUES ('demo', 'سلام', 'agent', 0, 0, 1, 2, 1)") }
        old.createStatement().use { st -> AppDatabase.MIGRATION_4_5_SQL.forEach { st.execute(it) } }
        assertEquals(describe(create(5)), describe(old))
        old.createStatement().use { st -> st.executeQuery("SELECT title, pinned, effort FROM chats").use { rs ->
            assertTrue(rs.next()); assertEquals("سلام", rs.getString(1)); assertEquals(1, rs.getInt(2)); assertEquals("medium", rs.getString(3))
        } }
    }

    @Test fun fullChain2to5() {
        val db = create(2)
        db.createStatement().use { st -> (AppDatabase.MIGRATION_2_3_SQL + AppDatabase.MIGRATION_3_4_SQL + AppDatabase.MIGRATION_4_5_SQL).forEach { st.execute(it) } }
        assertEquals(describe(create(5)), describe(db))
        assertEquals(5, Json.parseToJsonElement(File(schemaDir, "5.json").readText()).jsonObject["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
    }

    @Test fun migration1to2MatchesSchema2AndKeepsChats() {
        val old = create(1)
        old.createStatement().use { it.execute("INSERT INTO chats (projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt) VALUES ('demo', 'سلام', 'agent', 0, 0, 1, 2)") }
        old.createStatement().use { st -> AppDatabase.MIGRATION_1_2_SQL.forEach { st.execute(it) } }
        assertEquals(describe(create(2)), describe(old))
        old.createStatement().use { st -> st.executeQuery("SELECT title, background FROM chats").use { rs ->
            assertTrue(rs.next()); assertEquals("سلام", rs.getString(1)); assertEquals(0, rs.getInt(2))
        } }
    }

    @Test fun fullChain1to5() {
        val db = create(1)
        db.createStatement().use { st -> (AppDatabase.MIGRATION_1_2_SQL + AppDatabase.MIGRATION_2_3_SQL + AppDatabase.MIGRATION_3_4_SQL + AppDatabase.MIGRATION_4_5_SQL).forEach { st.execute(it) } }
        assertEquals(describe(create(5)), describe(db))
    }

    // ------------------------------------------------------------------ v1.4 batch 2: FTS4 session search (5 → 6)

    private fun insertMsg(c: Connection, chatId: Long, role: String, content: String, createdAt: Long) = c.prepareStatement(
        "INSERT INTO messages (chatId, role, content, inputTokens, outputTokens, compacted, isError, createdAt, hasCheckpoint) VALUES (?, ?, ?, 0, 0, 0, 0, ?, 0)").use {
        it.setLong(1, chatId); it.setString(2, role); it.setString(3, content); it.setLong(4, createdAt); it.executeUpdate()
    }

    /** Runs AppDatabase.SESSION_SEARCH_SQL with sqlite-jdbc (Room's :named args → ?). */
    private fun search(c: Connection, match: String, project: String?, exclude: Long = -1, limit: Int = 20): List<Pair<Long, String>> {
        val sql = AppDatabase.SESSION_SEARCH_SQL.replace(":match", "?1").replace(":project", "?2").replace(":excludeChat", "?3").replace(":limit", "?4")
        return c.prepareStatement(sql).use { ps ->
            ps.setString(1, match); if (project == null) ps.setNull(2, java.sql.Types.VARCHAR) else ps.setString(2, project); ps.setLong(3, exclude); ps.setInt(4, limit)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong("chatId") to rs.getString("snippet")) } }
        }
    }

    @Test fun migration5to6MatchesSchema6AndIndexesExistingMessages() {
        assertTrue("exported schema 6.json missing in $schemaDir", File(schemaDir, "6.json").exists())
        val old = create(5)
        old.createStatement().use { it.execute("INSERT INTO chats (id, projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt, pinned, effort) VALUES (1, 'demo', 'Gradle proxy', 'agent', 0, 0, 1, 2, 0, 'medium')") }
        old.createStatement().use { it.execute("INSERT INTO chats (id, projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt, pinned, effort) VALUES (2, 'other', 'سلام', 'ask', 0, 0, 1, 2, 0, 'medium')") }
        insertMsg(old, 1, "user", "The gradle build fails behind the proxy (aapt2 download)", 10)
        insertMsg(old, 1, "assistant", "Set systemProp.https.proxyHost in ~/.gradle/gradle.properties", 11)
        insertMsg(old, 1, "tool", "gradle tool output that must not be found", 12)
        insertMsg(old, 2, "user", "می‌خواهم پروکسی گریدل را درست کنم", 13)
        old.createStatement().use { st -> AppDatabase.MIGRATION_5_6_SQL.forEach { st.execute(it) } }
        assertEquals(describe(create(6)), describe(old))
        // the rebuild indexed rows written before the migration; tool rows are filtered out by the query
        assertEquals(listOf(1L, 1L), search(old, "gradle*", null).map { it.first })
        assertTrue(search(old, "proxy*", "demo").all { it.second.contains("«proxy") })
        assertEquals(listOf(2L), search(old, "پروکسی*", null).map { it.first })
        assertEquals(emptyList<Long>(), search(old, "پروکسی*", "demo").map { it.first })      // project filter
        assertEquals(emptyList<Long>(), search(old, "gradle*", null, exclude = 1).map { it.first })  // the asking chat is left out
        // the triggers keep it in sync: insert, update, delete
        insertMsg(old, 2, "assistant", "kotlin coroutines answer", 14)
        assertEquals(listOf(2L), search(old, "coroutin*", null).map { it.first })
        old.createStatement().use { it.execute("UPDATE messages SET content = 'rust answer' WHERE content = 'kotlin coroutines answer'") }
        assertTrue(search(old, "coroutin*", null).isEmpty()); assertEquals(1, search(old, "rust", null).size)
        old.createStatement().use { it.execute("DELETE FROM messages WHERE content = 'rust answer'") }
        assertTrue(search(old, "rust", null).isEmpty())
        // existing chats survive
        old.createStatement().use { st -> st.executeQuery("SELECT COUNT(*) FROM chats").use { rs -> assertTrue(rs.next()); assertEquals(2, rs.getInt(1)) } }
    }

    @Test fun fullChain1to6() {
        val db = create(1)
        db.createStatement().use { st -> (AppDatabase.MIGRATION_1_2_SQL + AppDatabase.MIGRATION_2_3_SQL + AppDatabase.MIGRATION_3_4_SQL + AppDatabase.MIGRATION_4_5_SQL + AppDatabase.MIGRATION_5_6_SQL).forEach { st.execute(it) } }
        assertEquals(describe(create(6)), describe(db))
        assertEquals(6, Json.parseToJsonElement(File(schemaDir, "6.json").readText()).jsonObject["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
    }

    @Test fun sessionSearchQueriesBuiltFromUserTextNeverBreakFts() {
        val db = create(6)
        db.createStatement().use { it.execute("INSERT INTO chats (id, projectName, title, mode, inputTokens, outputTokens, createdAt, updatedAt, pinned, effort) VALUES (1, 'p', 't', 'agent', 0, 0, 1, 2, 0, 'medium')") }
        insertMsg(db, 1, "user", "fix the NEAR crash in OR-gate \"quoted\" code", 1)
        listOf("\"unbalanced", "a OR b", "NEAR/3 x", "-minus *star", "(paren", "crash)", "c++ / c#", "fix: the").forEach { q ->
            val m = com.pocketagent.app.agent.SessionSearch.ftsQuery(q) ?: return@forEach
            search(db, m, null)   // must not throw an FTS syntax error
        }
        assertEquals(1, search(db, com.pocketagent.app.agent.SessionSearch.ftsQuery("CRASH quot")!!, null).size)
        assertEquals(0, search(db, com.pocketagent.app.agent.SessionSearch.ftsQuery("crash banana")!!, null).size)   // all words must match
    }
}
