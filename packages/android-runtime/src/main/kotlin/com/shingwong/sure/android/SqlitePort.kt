// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Conservative SQLite batch splitter.
 *
 * The bundled driver prepares exactly one statement at a time, so multi-statement
 * DDL must be split here. Semicolons inside strings, quoted identifiers, line
 * comments, block comments, and `CREATE TRIGGER ... BEGIN ... END` bodies are
 * not terminators. `CASE ... END` inside a trigger body is tracked separately
 * from the body's own `END`.
 */
object SqlBatch {
    fun split(sql: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var index = 0
        var quote: Char? = null
        var lineComment = false
        var blockComment = false
        var isTrigger = false
        var inTriggerBody = false
        var caseDepth = 0
        var meaningful = false
        val word = StringBuilder()

        fun flushWord() {
            if (word.isEmpty()) return
            when (word.toString().uppercase()) {
                "TRIGGER" -> isTrigger = true
                "BEGIN" -> if (isTrigger && !inTriggerBody) inTriggerBody = true
                "CASE" -> if (inTriggerBody) caseDepth += 1
                "END" -> if (inTriggerBody) {
                    if (caseDepth > 0) caseDepth -= 1 else inTriggerBody = false
                }
            }
            word.clear()
        }

        fun append(char: Char) {
            current.append(char)
            meaningful = true
        }

        while (index < sql.length) {
            val char = sql[index]
            val next = if (index + 1 < sql.length) sql[index + 1] else '\u0000'
            if (lineComment) {
                current.append(char)
                if (char == '\n') lineComment = false
                index += 1
                continue
            }
            if (blockComment) {
                current.append(char)
                if (char == '*' && next == '/') {
                    current.append(next)
                    blockComment = false
                    index += 2
                } else {
                    index += 1
                }
                continue
            }
            if (quote != null) {
                append(char)
                if (char == quote) {
                    if (next == quote && quote != ']') {
                        append(next)
                        index += 2
                        continue
                    }
                    quote = null
                }
                index += 1
                continue
            }
            when {
                char == '-' && next == '-' -> {
                    flushWord()
                    current.append(char).append(next)
                    lineComment = true
                    index += 2
                }
                char == '/' && next == '*' -> {
                    flushWord()
                    current.append(char).append(next)
                    blockComment = true
                    index += 2
                }
                char == '\'' || char == '"' || char == '`' -> {
                    flushWord()
                    quote = char
                    append(char)
                    index += 1
                }
                char == '[' -> {
                    flushWord()
                    quote = ']'
                    append(char)
                    index += 1
                }
                char == ';' -> {
                    flushWord()
                    current.append(char)
                    if (!inTriggerBody) {
                        if (meaningful) out.add(current.toString().trim())
                        current.clear()
                        meaningful = false
                        isTrigger = false
                        inTriggerBody = false
                        caseDepth = 0
                    }
                    index += 1
                }
                char.isLetterOrDigit() || char == '_' -> {
                    word.append(char)
                    append(char)
                    index += 1
                }
                char.isWhitespace() -> {
                    flushWord()
                    current.append(char)
                    index += 1
                }
                else -> {
                    flushWord()
                    append(char)
                    index += 1
                }
            }
        }
        flushWord()
        val tail = current.toString().trim()
        if (meaningful && tail.isNotEmpty()) out.add(tail)
        return out
    }
}

/** Immutable bounds for the bundled SQLite port. */
data class SqliteConfig(
    val timeoutMs: Int = 30_000,
    val busyTimeoutMs: Int = 5_000,
    val maxHandles: Int = 8,
    val maxStatementsPerBatch: Int = 512,
) {
    init {
        require(timeoutMs in 1..300_000) { "timeoutMs is out of range" }
        require(busyTimeoutMs in 0..120_000) { "busyTimeoutMs is out of range" }
        require(maxHandles in 1..64) { "maxHandles is out of range" }
        require(maxStatementsPerBatch in 1..4096) { "maxStatementsPerBatch is out of range" }
    }
}

/** One statement result in the JSON shape shared with `bridge-js`. */
data class SqliteResult(
    val columns: List<String>,
    val rows: List<List<Any?>>,
    val changes: Long,
    val lastInsertRowId: Long?,
) {
    fun toJson(): Map<String, Any?> = BridgeJson.obj(
        "columns" to columns,
        "rows" to rows,
        "changes" to changes,
        "lastInsertRowId" to lastInsertRowId,
    )
}

/**
 * Bundled modern SQLite port (SQLite 3.50.1 through
 * `androidx.sqlite:sqlite-bundled`).
 *
 * Databases live in [Context.getNoBackupFilesDir], so they are excluded from
 * cloud backup and device transfer. `exec`/`batch` use the splitter above, so
 * trigger bodies, quoted semicolons, FTS5, `RETURNING`, JSON1, and pragma result
 * sets all pass through unchanged. The driver's parameter binding is used for
 * every caller value; SQL text is never built by concatenating parameters.
 */
class SqlitePort(
    context: Context,
    private val config: SqliteConfig = SqliteConfig(),
) {
    private val directory = File(context.noBackupFilesDir, "sure-sqlite")
    private val driver = BundledSQLiteDriver()
    private val handles = ConcurrentHashMap<String, Handle>()
    private val nextId = AtomicInteger(1)

    fun open(name: String): Map<String, Any?> {
        PortNames.requireRecordName(name, BridgeErrors.SQLITE)
        if (handles.size >= config.maxHandles) {
            throw BridgeException(BridgeErrors.SQLITE, "too many open databases")
        }
        directory.mkdirs()
        val file = File(directory, name)
        val connection = try {
            driver.open(file.absolutePath)
        } catch (error: SQLiteException) {
            throw BridgeException(BridgeErrors.SQLITE, "database could not be opened", error)
        } catch (error: RuntimeException) {
            throw BridgeException(BridgeErrors.SQLITE, "database could not be opened", error)
        }
        configure(connection)
        val handle = Handle("db-${nextId.getAndIncrement()}", connection, config.timeoutMs)
        handles[handle.id] = handle
        return BridgeJson.obj("handle" to handle.id)
    }

    fun exec(handleId: String, sql: String, params: List<Any?>): Map<String, Any?> {
        val statements = SqlBatch.split(sql)
        if (statements.isEmpty()) {
            throw BridgeException(BridgeErrors.SQLITE, "sql is empty")
        }
        if (params.isNotEmpty() && statements.size != 1) {
            throw BridgeException(BridgeErrors.SQLITE, "parameters require exactly one statement")
        }
        val handle = requireHandle(handleId)
        return run(handle) { connection ->
            var result = SqliteResult(emptyList(), emptyList(), 0, null)
            for (statement in statements) {
                result = executeStatement(
                    connection,
                    statement,
                    if (statements.size == 1) params else emptyList(),
                )
            }
            result.toJson()
        }
    }

    fun batch(
        handleId: String,
        statements: List<Pair<String, List<Any?>>>,
        transaction: Boolean,
    ): Map<String, Any?> {
        if (statements.isEmpty()) {
            throw BridgeException(BridgeErrors.SQLITE, "batch is empty")
        }
        if (statements.size > config.maxStatementsPerBatch) {
            throw BridgeException(BridgeErrors.SQLITE, "batch is too large")
        }
        val expanded = ArrayList<Pair<String, List<Any?>>>()
        for ((sql, params) in statements) {
            val split = SqlBatch.split(sql)
            if (split.isEmpty()) throw BridgeException(BridgeErrors.SQLITE, "sql is empty")
            if (params.isNotEmpty() && split.size != 1) {
                throw BridgeException(BridgeErrors.SQLITE, "parameters require exactly one statement")
            }
            for (statement in split) {
                expanded.add(statement to if (split.size == 1) params else emptyList())
            }
        }
        if (expanded.size > config.maxStatementsPerBatch) {
            throw BridgeException(BridgeErrors.SQLITE, "batch is too large")
        }
        val handle = requireHandle(handleId)
        return run(handle) { connection ->
            val results = ArrayList<Map<String, Any?>>()
            if (transaction) executeRaw(connection, "BEGIN IMMEDIATE;", emptyList())
            try {
                for ((statement, params) in expanded) {
                    results.add(executeStatement(connection, statement, params).toJson())
                }
                if (transaction) executeRaw(connection, "COMMIT;", emptyList())
            } catch (error: BridgeException) {
                if (transaction) runCatching { executeRaw(connection, "ROLLBACK;", emptyList()) }
                throw error
            }
            BridgeJson.obj("results" to results)
        }
    }

    fun pragma(handleId: String, name: String): Map<String, Any?> {
        if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
            throw BridgeException(BridgeErrors.SQLITE, "pragma name is invalid")
        }
        return exec(handleId, "PRAGMA $name;", emptyList())
    }

    fun close(handleId: String): Boolean {
        val handle = handles.remove(handleId) ?: return false
        handle.closed = true
        handle.executor.shutdownNow()
        runCatching { handle.executor.awaitTermination(1, TimeUnit.SECONDS) }
        runCatching { handle.connection.close() }
        return true
    }

    fun closeAll() {
        for (id in handles.keys.toList()) close(id)
    }

    private fun configure(connection: SQLiteConnection) {
        runCatching { connection.prepare("PRAGMA foreign_keys = ON;").use { it.step() } }
        runCatching { connection.prepare("PRAGMA busy_timeout = ${config.busyTimeoutMs};").use { it.step() } }
        runCatching { connection.prepare("PRAGMA journal_mode = WAL;").use { it.step() } }
    }

    private fun executeRaw(
        connection: SQLiteConnection,
        sql: String,
        params: List<Any?>,
    ): SqliteResult = executeStatement(connection, sql, params)

    private fun executeStatement(
        connection: SQLiteConnection,
        sql: String,
        params: List<Any?>,
    ): SqliteResult {
        try {
            connection.prepare(sql).use { statement ->
                bind(statement, params)
                val columns = ArrayList<String>()
                val columnCount = statement.getColumnCount()
                for (index in 0 until columnCount) columns.add(statement.getColumnName(index))
                val rows = ArrayList<List<Any?>>()
                while (statement.step()) {
                    if (rows.size >= MAX_ROWS) {
                        throw BridgeException(BridgeErrors.SQLITE, "result set exceeds the row cap")
                    }
                    val row = ArrayList<Any?>(columnCount)
                    for (index in 0 until columnCount) row.add(readColumn(statement, index))
                    rows.add(row)
                }
                return SqliteResult(
                    columns = columns,
                    rows = rows,
                    changes = scalarLong(connection, "SELECT changes();") ?: 0L,
                    lastInsertRowId = scalarLong(connection, "SELECT last_insert_rowid();"),
                )
            }
        } catch (error: BridgeException) {
            throw error
        } catch (_: SQLiteException) {
            throw BridgeException(BridgeErrors.SQLITE, "sqlite statement failed")
        } catch (_: RuntimeException) {
            throw BridgeException(BridgeErrors.SQLITE, "sqlite statement failed")
        }
    }

    private fun bind(statement: SQLiteStatement, params: List<Any?>) {
        for ((offset, value) in params.withIndex()) {
            val index = offset + 1
            when (value) {
                null -> statement.bindNull(index)
                is Boolean -> statement.bindLong(index, if (value) 1 else 0)
                is Long -> statement.bindLong(index, value)
                is Int -> statement.bindLong(index, value.toLong())
                is Double -> statement.bindDouble(index, value)
                is Float -> statement.bindDouble(index, value.toDouble())
                is String -> statement.bindText(index, value)
                is Map<*, *> -> {
                    val encoded = BridgeJson.string(value["base64"])
                        ?: throw BridgeException(BridgeErrors.SQLITE, "blob parameter is invalid")
                    val bytes = try {
                        Base64.getDecoder().decode(encoded)
                    } catch (_: IllegalArgumentException) {
                        throw BridgeException(BridgeErrors.SQLITE, "blob parameter is invalid")
                    }
                    statement.bindBlob(index, bytes)
                }
                else -> throw BridgeException(BridgeErrors.SQLITE, "parameter type is not supported")
            }
        }
    }

    private fun readColumn(statement: SQLiteStatement, index: Int): Any? {
        if (statement.isNull(index)) return null
        return when (statement.getColumnType(index)) {
            TYPE_INTEGER -> statement.getLong(index)
            TYPE_FLOAT -> statement.getDouble(index)
            TYPE_TEXT -> statement.getText(index)
            TYPE_BLOB -> Base64.getEncoder().encodeToString(statement.getBlob(index))
            else -> statement.getText(index)
        }
    }

    private fun scalarLong(connection: SQLiteConnection, sql: String): Long? {
        return try {
            connection.prepare(sql).use { statement ->
                if (!statement.step() || statement.isNull(0)) null else statement.getLong(0)
            }
        } catch (_: SQLiteException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun <T> run(handle: Handle, block: (SQLiteConnection) -> T): T {
        if (handle.closed) throw BridgeException(BridgeErrors.SQLITE, "database is closed")
        val future = handle.executor.submit(Callable { block(handle.connection) })
        return try {
            future.get(handle.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw BridgeException(BridgeErrors.SQLITE, "sqlite operation timed out")
        } catch (_: InterruptedException) {
            future.cancel(true)
            throw BridgeException(BridgeErrors.SQLITE, "sqlite operation was cancelled")
        } catch (error: ExecutionException) {
            when (val cause = error.cause) {
                is BridgeException -> throw cause
                else -> throw BridgeException(BridgeErrors.SQLITE, "sqlite operation failed")
            }
        }
    }

    private fun requireHandle(handleId: String): Handle {
        if (handleId.isEmpty() || handleId.length > BridgeFrame.MAX_IDENTIFIER_LENGTH) {
            throw BridgeException(BridgeErrors.SQLITE, "database handle is invalid")
        }
        return handles[handleId] ?: throw BridgeException(BridgeErrors.SQLITE, "database is not open")
    }

    private class Handle(
        val id: String,
        val connection: SQLiteConnection,
        val timeoutMs: Int,
    ) {
        val executor: ExecutorService = Executors.newSingleThreadExecutor()
        @Volatile var closed = false
    }

    private companion object {
        const val MAX_ROWS = 100_000
        const val TYPE_INTEGER = 1
        const val TYPE_FLOAT = 2
        const val TYPE_TEXT = 3
        const val TYPE_BLOB = 4
    }
}

/** Bridge adapter for `sqlite` (`open/exec/batch/transaction/pragma/close`). */
class SqliteHandler(private val port: SqlitePort) : AsyncPortHandler("sqlite") {
    override fun handle(op: String, params: Map<String, Any?>): Any? {
        return when (op) {
            "open" -> port.open(requireString(params, "name"))
            "exec" -> port.exec(
                requireString(params, "handle"),
                requireString(params, "sql"),
                requireParams(params["params"]),
            )
            "batch" -> port.batch(
                requireString(params, "handle"),
                requireStatements(params["statements"]),
                BridgeJson.bool(params["transaction"]) == true,
            )
            "transaction" -> port.batch(
                requireString(params, "handle"),
                requireStatements(params["statements"]),
                transaction = true,
            )
            "pragma" -> port.pragma(requireString(params, "handle"), requireString(params, "name"))
            "close" -> BridgeJson.obj("closed" to port.close(requireString(params, "handle")))
            else -> throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported sqlite operation")
        }
    }

    override fun onClosed() {
        port.closeAll()
    }

    private fun requireString(params: Map<String, Any?>, key: String): String =
        BridgeJson.string(params[key]) ?: throw BridgeException(BridgeErrors.SQLITE, "$key is required")

    private fun requireParams(value: Any?): List<Any?> {
        if (value == null) return emptyList()
        return BridgeJson.asArray(value) ?: throw BridgeException(BridgeErrors.SQLITE, "params must be an array")
    }

    private fun requireStatements(value: Any?): List<Pair<String, List<Any?>>> {
        val array = BridgeJson.asArray(value)
            ?: throw BridgeException(BridgeErrors.SQLITE, "statements must be an array")
        return array.map { item ->
            val objectValue = BridgeJson.asObject(item)
                ?: throw BridgeException(BridgeErrors.SQLITE, "statement must be an object")
            val sql = BridgeJson.string(objectValue["sql"])
                ?: throw BridgeException(BridgeErrors.SQLITE, "statement sql is required")
            sql to requireParams(objectValue["params"])
        }
    }
}
