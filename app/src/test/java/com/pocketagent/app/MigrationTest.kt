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
}
