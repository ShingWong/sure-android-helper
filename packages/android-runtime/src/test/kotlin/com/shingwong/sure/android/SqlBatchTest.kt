// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlBatchTest {
    @Test
    fun keepsTriggerBodyAndQuotedSemicolonsTogether() {
        val sql = """
            -- SPDX fixture
            CREATE TABLE t (id INTEGER PRIMARY KEY, body TEXT);
            CREATE TRIGGER tr AFTER INSERT ON t BEGIN
              INSERT INTO t(body) VALUES ('a;b');
              INSERT INTO t(body) VALUES (new.body);
            END;
            INSERT INTO t(body) VALUES ('it''s;fine');
        """.trimIndent()
        val statements = SqlBatch.split(sql)
        assertEquals(3, statements.size)
        assertTrue(statements[0].contains("CREATE TABLE t"))
        assertTrue(statements[1].startsWith("CREATE TRIGGER"))
        assertTrue(statements[1].trimEnd().endsWith("END;"))
        assertTrue(statements[2].contains("it''s;fine"))
    }

    @Test
    fun handlesCommentsAndQuotedIdentifiers() {
        val sql = "CREATE TABLE \"a;b\" (`c;d` TEXT); /* ; */ INSERT INTO \"a;b\" VALUES (';'); -- ;\nSELECT 1;"
        val statements = SqlBatch.split(sql)
        assertEquals(3, statements.size)
        assertEquals("CREATE TABLE \"a;b\" (`c;d` TEXT);", statements[0])
        assertEquals("/* ; */ INSERT INTO \"a;b\" VALUES (';');", statements[1])
        assertTrue(statements[2].trimEnd().endsWith("SELECT 1;"))
    }

    @Test
    fun caseExpressionEndDoesNotCloseTriggerBody() {
        val sql = """
            CREATE TRIGGER tr AFTER UPDATE ON t BEGIN
              UPDATE t SET body = CASE WHEN new.body IS NULL THEN 'x;y' ELSE new.body END;
              INSERT INTO t(body) VALUES ('tail;value');
            END;
            SELECT 2;
        """.trimIndent()
        val statements = SqlBatch.split(sql)
        assertEquals(2, statements.size)
        assertTrue(statements[0].contains("CASE"))
        assertTrue(statements[0].trimEnd().endsWith("END;"))
        assertEquals("SELECT 2;", statements[1])
    }

    @Test
    fun bracketQuotesAndDoubledQuotesAreHandled() {
        val sql = "CREATE TABLE [x;y] (a TEXT); INSERT INTO [x;y] VALUES (\"a\"\"b;c\");"
        val statements = SqlBatch.split(sql)
        assertEquals(2, statements.size)
        assertEquals("CREATE TABLE [x;y] (a TEXT);", statements[0])
        assertTrue(statements[1].contains("\"a\"\"b;c\""))
    }

    @Test
    fun ignoresCommentOnlyAndWhitespaceTail() {
        val sql = "  -- only a comment\n /* block */ \n"
        assertEquals(0, SqlBatch.split(sql).size)
        assertEquals(1, SqlBatch.split("SELECT 1").size)
    }

    @Test
    fun transactionAndPragmaStatementsSplitIndependently() {
        val sql = "BEGIN IMMEDIATE; PRAGMA foreign_keys = ON; COMMIT;"
        assertEquals(3, SqlBatch.split(sql).size)
    }
}
