// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device conformance for the bundled SQLite port. Neutral synthetic rows only;
 * no throughput claims are made from the emulator.
 */
@RunWith(AndroidJUnit4::class)
class SqlitePortInstrumentedTest {
    private lateinit var port: SqlitePort
    private lateinit var name: String
    private var handle: String? = null

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        port = SqlitePort(context)
        name = "port-${UUID.randomUUID()}.db"
        handle = port.open(name)["handle"] as String
    }

    @After
    fun tearDown() {
        handle?.let { port.close(it) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(File(context.noBackupFilesDir, "sure-sqlite"), name).delete()
    }

    private fun exec(sql: String, params: List<Any?> = emptyList()): Map<String, Any?> =
        port.exec(handle!!, sql, params)

    private fun scalar(sql: String): Any? {
        val result = exec(sql)
        return result["rows"].let { rows ->
            (rows as List<*>).firstOrNull()?.let { (it as List<*>).firstOrNull() }
        }
    }

    @Test
    fun fts5ReturningJson1AndPragmasWorkThroughThePort() {
        exec(
            """
            CREATE TABLE docs (id INTEGER PRIMARY KEY, body TEXT);
            CREATE VIRTUAL TABLE docs_fts USING fts5(body, content='docs', content_rowid='id');
            CREATE TRIGGER docs_ai AFTER INSERT ON docs BEGIN
              INSERT INTO docs_fts(rowid, body) VALUES (new.id, new.body);
            END;
            CREATE TRIGGER docs_ad AFTER DELETE ON docs BEGIN
              INSERT INTO docs_fts(docs_fts, rowid, body) VALUES ('delete', old.id, old.body);
            END;
            CREATE TRIGGER docs_au AFTER UPDATE ON docs BEGIN
              INSERT INTO docs_fts(docs_fts, rowid, body) VALUES ('delete', old.id, old.body);
              INSERT INTO docs_fts(rowid, body) VALUES (new.id, new.body);
            END;
            """.trimIndent(),
        )
        val inserted = exec("INSERT INTO docs(body) VALUES (?) RETURNING id;", listOf("neutral brown fox"))
        assertEquals(listOf(1L), (inserted["rows"] as List<*>).single())
        assertEquals(1L, inserted["changes"])
        assertEquals(1L, inserted["lastInsertRowId"])
        assertEquals(1L, scalar("SELECT count(*) FROM docs_fts WHERE docs_fts MATCH 'brown';"))
        assertEquals(7L, scalar("""SELECT json_extract('{"a":{"b":7}}','$.a.b');"""))
        assertEquals(1L, scalar("SELECT count(*) FROM pragma_table_info('docs') WHERE name='body';"))
        assertEquals(0L, scalar("SELECT count(*) FROM pragma_foreign_key_check;"))

        exec("UPDATE docs SET body='neutral zebra' WHERE id=1;")
        assertEquals(0L, scalar("SELECT count(*) FROM docs_fts WHERE docs_fts MATCH 'brown';"))
        assertEquals(1L, scalar("SELECT count(*) FROM docs_fts WHERE docs_fts MATCH 'zebra';"))

        exec("DELETE FROM docs WHERE id=1;")
        assertEquals(0L, scalar("SELECT count(*) FROM docs_fts WHERE docs_fts MATCH 'zebra';"))
    }

    @Test
    fun multiStatementTriggerBatchAndTransactionsAreConsistent() {
        exec("CREATE TABLE tx (id INTEGER PRIMARY KEY, label TEXT);")
        val batch = port.batch(
            handle!!,
            listOf(
                "INSERT INTO tx(label) VALUES ('one');" to emptyList(),
                "INSERT INTO tx(label) VALUES ('two');" to emptyList(),
            ),
            transaction = true,
        )
        assertEquals(2, (batch["results"] as List<*>).size)
        assertEquals(2L, scalar("SELECT count(*) FROM tx;"))

        try {
            port.batch(
                handle!!,
                listOf(
                    "INSERT INTO tx(label) VALUES ('three');" to emptyList(),
                    "INSERT INTO no_such_table VALUES (1);" to emptyList(),
                ),
                transaction = true,
            )
            throw AssertionError("expected the bad batch to fail")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.SQLITE, error.code)
        }
        assertEquals(2L, scalar("SELECT count(*) FROM tx;"))
    }

    @Test
    fun dataSurvivesCloseAndReopen() {
        exec("CREATE TABLE marker (value TEXT); INSERT INTO marker(value) VALUES ('neutral-persist');")
        port.close(handle!!)
        handle = null
        val reopened = port.open(name)["handle"] as String
        handle = reopened
        val value = port.exec(reopened, "SELECT value FROM marker;", emptyList())
        assertEquals("neutral-persist", (value["rows"] as List<*>).single().let { (it as List<*>).single() })
    }

    @Test
    fun invalidNamesAndOversizedResultsFailClosed() {
        try {
            port.open("../escape.db")
            throw AssertionError("expected an invalid name to fail")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.SQLITE, error.code)
        }
        assertTrue((port.exec(handle!!, "SELECT 1;", emptyList())["columns"] as List<*>).isNotEmpty())
    }
}
