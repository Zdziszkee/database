package me.zdziszkee.database.sqllogictest

import io.prometheus.metrics.model.registry.PrometheusRegistry
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.storage.Value
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

private const val DEFAULT_ENGINE = "database"
private const val MAX_SAMPLES = 100
private const val MAX_DETAIL = 500

private val HASH_LINE = Regex("""^(\d+) values hashing to ([0-9a-f]{32})$""")

private val UNSUPPORTED_WORDS =
    setOf(
        "ANALYZE",
        "ATTACH",
        "BIGINT",
        "BLOB",
        "BYTEA",
        "DETACH",
        "EXPLAIN",
        "GENERATED",
        "IDENTITY",
        "PRAGMA",
        "RETURNING",
        "SERIAL",
        "SMALLINT",
        "TINYINT",
        "TRUNCATE",
        "VACUUM",
    )

internal class Runner(
    private val engine: String = DEFAULT_ENGINE,
    private val registry: PrometheusRegistry = PrometheusRegistry(),
) {
    fun run(
        text: String,
        name: String,
    ): Report {
        val records =
            try {
                Parser(text).parse()
            } catch (exception: IllegalStateException) {
                return parseFailure(name, exception.message)
            } catch (exception: IllegalArgumentException) {
                return parseFailure(name, exception.message)
            }
        return runRecords(records, name)
    }

    fun runFile(path: Path): Report = run(path.readText(), path.fileName.toString())

    fun runDirectory(directory: Path): Report {
        val files =
            Files.walk(directory.toRealPath()).use { paths ->
                paths
                    .filter { Files.isRegularFile(it) }
                    .filter { path ->
                        val name = path.fileName.toString()
                        name.endsWith(".test") || name.endsWith(".slt") || name.endsWith(".sql")
                    }.sorted()
                    .toList()
            }
        return files.map(::runFile).combined(MAX_SAMPLES)
    }

    private fun parseFailure(
        name: String,
        message: String?,
    ): Report {
        val tally = Tally()
        tally.fail(name, 0, Category.UNSUPPORTED, "sqllogictest parse: $message")
        return tally.report(files = 1)
    }

    private fun runRecords(
        records: List<Record>,
        name: String,
    ): Report {
        val tally = Tally()
        val database = Database(registry)
        val labels = mutableMapOf<String, String>()
        for (record in records) {
            if (!runRecord(record, database, labels, tally, name)) break
        }
        return tally.report(files = 1)
    }

    private fun runRecord(
        record: Record,
        database: Database,
        labels: MutableMap<String, String>,
        tally: Tally,
        file: String,
    ): Boolean =
        when (record) {
            is Record.Halt -> {
                runHalt(record, tally)
            }

            is Record.Statement -> {
                if (shouldRun(record)) runStatement(record, database, tally, file) else tally.skip()
                true
            }

            is Record.Query -> {
                if (shouldRun(record)) runQuery(record, database, labels, tally, file) else tally.skip()
                true
            }
        }

    private fun runHalt(
        record: Record.Halt,
        tally: Tally,
    ): Boolean {
        if (!shouldRun(record)) tally.skip()
        return !shouldRun(record)
    }

    private fun runStatement(
        record: Record.Statement,
        database: Database,
        tally: Tally,
        file: String,
    ) {
        try {
            execute(database, record.sql)
            if (record.expectError) {
                tally.fail(file, record.line, Category.ERROR_MISMATCH, "expected error but succeeded: ${record.sql}")
            } else {
                tally.pass()
            }
        } catch (exception: Failure) {
            if (record.expectError) {
                tally.pass()
            } else {
                tally
                    .fail(file, record.line, categoryFor(exception, record.sql), "${exception.message}: ${record.sql}")
            }
        } catch (exception: RuntimeException) {
            if (record.expectError) {
                tally.pass()
            } else {
                tally.fail(file, record.line, Category.EXECUTION_ERROR, "${exception.message}: ${record.sql}")
            }
        }
    }

    private fun runQuery(
        record: Record.Query,
        database: Database,
        labels: MutableMap<String, String>,
        tally: Tally,
        file: String,
    ) {
        if (record.types.any { it !in "TIR" }) {
            tally.fail(file, record.line, Category.UNSUPPORTED, "unknown type character in '${record.types}': ${record.sql}")
            return
        }
        try {
            val executed = execute(database, record.sql)
            if (executed.rows == null) {
                tally.fail(file, record.line, Category.WRONG_RESULT, "expected a single row result: ${record.sql}")
            } else {
                checkQuery(record, executed, labels, tally, file)
            }
        } catch (exception: Failure) {
            tally.fail(file, record.line, categoryFor(exception, record.sql), "${exception.message}: ${record.sql}")
        } catch (exception: RuntimeException) {
            tally.fail(file, record.line, Category.EXECUTION_ERROR, "${exception.message}: ${record.sql}")
        }
    }

    private fun checkQuery(
        record: Record.Query,
        executed: Executed,
        labels: MutableMap<String, String>,
        tally: Tally,
        file: String,
    ) {
        if (executed.columns != record.types.length) {
            tally
                .fail(
                    file,
                    record.line,
                    Category.WRONG_RESULT,
                    "expected ${record.types.length} columns, got ${executed.columns}: ${record.sql}",
                )
            return
        }
        val rows = executed.rows ?: error("rows checked by caller")
        val rendered = rows.map { row -> row.mapIndexed { column, value -> render(value, record.types[column]) } }
        val actual = orderedValues(rendered, record.sort)
        val hash = md5(actual)
        val labelMismatch = labelMismatch(record.label, hash, labels)
        val expectedHash = record.expected.singleOrNull()?.takeIf { HASH_LINE.matches(it) }
        if (expectedHash != null) {
            checkHash(record, actual.size, hash, expectedHash, labelMismatch, tally, file)
        } else {
            checkValues(record, actual, hash, labelMismatch, tally, file)
        }
    }

    private fun checkHash(
        record: Record.Query,
        count: Int,
        hash: String,
        expected: String,
        labelMismatch: Boolean,
        tally: Tally,
        file: String,
    ) {
        val actual = "$count values hashing to $hash"
        if (actual == expected && !labelMismatch) {
            tally.pass()
        } else {
            tally
                .fail(
                    file,
                    record.line,
                    Category.WRONG_RESULT,
                    "expected hash $expected, got $actual labelMismatch=$labelMismatch: ${record.sql}",
                )
        }
    }

    private fun checkValues(
        record: Record.Query,
        actual: List<String>,
        hash: String,
        labelMismatch: Boolean,
        tally: Tally,
        file: String,
    ) {
        if (actual == record.expected && !labelMismatch) {
            tally.pass()
            return
        }
        val detail =
            if (labelMismatch) {
                "label '${record.label}' hash $hash disagrees with earlier query: ${record.sql}"
            } else {
                "${firstDifference(record.expected, actual)}: ${record.sql}"
            }
        tally.fail(file, record.line, Category.WRONG_RESULT, detail)
    }

    private fun labelMismatch(
        label: String?,
        hash: String,
        labels: MutableMap<String, String>,
    ): Boolean {
        if (label == null) return false
        val previous = labels.put(label, hash)
        return previous != null && previous != hash
    }

    private fun shouldRun(record: Record): Boolean =
        record.conditions.all { condition ->
            if (condition.skip) !condition.engine.equals(engine, ignoreCase = true) else condition.engine.equals(engine, ignoreCase = true)
        }
}

private data class Executed(
    val rows: List<List<Value>>?,
    val columns: Int,
)

private class Tally {
    private var passed: Int = 0
    private var skipped: Int = 0
    private var unsupported: Int = 0
    private var wrongResult: Int = 0
    private var executionError: Int = 0
    private var errorMismatch: Int = 0
    private val samples: MutableList<FailureEntry> = mutableListOf()

    fun pass() {
        passed++
    }

    fun skip() {
        skipped++
    }

    fun fail(
        file: String,
        line: Int,
        category: Category,
        detail: String,
    ) {
        when (category) {
            Category.UNSUPPORTED -> unsupported++
            Category.WRONG_RESULT -> wrongResult++
            Category.EXECUTION_ERROR -> executionError++
            Category.ERROR_MISMATCH -> errorMismatch++
        }
        if (samples.size < MAX_SAMPLES) {
            samples += FailureEntry(file, line, category, detail.take(MAX_DETAIL))
        }
    }

    fun report(files: Int): Report =
        Report(files, passed, skipped, unsupported, wrongResult, executionError, errorMismatch, samples.toList())
}

private fun execute(
    database: Database,
    sql: String,
): Executed {
    val results = database.execute(sql)
    var rows: List<List<Value>>? = null
    var columns = 0
    var rowResults = 0
    for (result in results) {
        if (result is Rows) {
            rowResults++
            columns = result.columns.size
            rows = result.asSequence().map { it.values }.toList()
        }
    }
    return Executed(if (rowResults == 1) rows else null, columns)
}

private fun categoryFor(
    error: Failure,
    sql: String,
): Category =
    when {
        unsupportedConstruct(sql) != null -> Category.UNSUPPORTED
        error.message?.contains("(at position ") == true -> Category.UNSUPPORTED
        else -> Category.EXECUTION_ERROR
    }

private fun unsupportedConstruct(sql: String): String? {
    val words = Regex("[A-Za-z]+").findAll(sql).map { it.value.uppercase() }.toList()
    return words.firstOrNull { it in UNSUPPORTED_WORDS }
}

private fun orderedValues(
    rows: List<List<String>>,
    sort: SortMode,
): List<String> =
    when (sort) {
        SortMode.NOSORT -> rows.flatten()
        SortMode.ROWSORT -> rows.sortedWith(RowComparator).flatten()
        SortMode.VALUESORT -> rows.flatten().sorted()
    }

private val RowComparator: Comparator<List<String>> =
    Comparator { left, right ->
        var result = 0
        var column = 0
        while (result == 0 && column < minOf(left.size, right.size)) {
            result = left[column].compareTo(right[column])
            column++
        }
        if (result == 0) result = left.size.compareTo(right.size)
        result
    }

private fun firstDifference(
    expected: List<String>,
    actual: List<String>,
): String {
    val common = minOf(expected.size, actual.size)
    for (index in 0 until common) {
        if (expected[index] != actual[index]) {
            return "value $index: expected ${expected[index]}, got ${actual[index]} " +
                "(expected ${expected.size} values, actual ${actual.size})"
        }
    }
    return "expected ${expected.size} values, got ${actual.size}"
}

private fun md5(values: List<String>): String {
    val digest = MessageDigest.getInstance("MD5")
    for (value in values) {
        digest.update(value.toByteArray(Charsets.UTF_8))
        digest.update("\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(Locale.US, byte.toInt() and 0xff) }
}

private fun render(
    value: Value,
    type: Char,
): String {
    if (value is Value.Null) return "NULL"
    return when (type) {
        'I' -> integerText(value)
        'R' -> String.format(Locale.US, "%.3f", realValue(value))
        'T' -> sanitize(textValue(value))
        else -> sanitize(value.toString())
    }
}

private fun integerText(value: Value): String =
    when (value) {
        is Value.Integer -> value.value.toString()

        is Value.Real -> value.value.toLong().toString()

        is Value.Decimal -> value.value.toLong().toString()

        is Value.Boolean -> if (value.value) "1" else "0"

        is Value.Text -> leadingLong(value.value)

        is Value.Null -> "NULL"

        is Value.Date,
        is Value.Time,
        is Value.Timestamp,
        is Value.Blob,
        -> leadingLong(value.toString())
    }

private fun realValue(value: Value): Double =
    when (value) {
        is Value.Integer -> value.value.toDouble()

        is Value.Real -> value.value

        is Value.Decimal -> value.value.toDouble()

        is Value.Boolean -> if (value.value) 1.0 else 0.0

        is Value.Text -> leadingDouble(value.value)

        is Value.Null,
        is Value.Date,
        is Value.Time,
        is Value.Timestamp,
        is Value.Blob,
        -> 0.0
    }

private fun textValue(value: Value): String =
    when (value) {
        is Value.Text -> value.value
        is Value.Boolean -> if (value.value) "1" else "0"
        else -> value.toString()
    }

private fun sanitize(text: String): String {
    if (text.isEmpty()) return "(empty)"
    return buildString {
        for (character in text) {
            append(if (character.code < 32 || character.code > 126) '@' else character)
        }
    }
}

private fun leadingLong(text: String): String = Regex("""^\s*([+-]?\d+)""").find(text)?.groupValues?.get(1) ?: "0"

private fun leadingDouble(text: String): Double =
    Regex("""^\s*([+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?)""")
        .find(text)
        ?.groupValues
        ?.get(1)
        ?.toDoubleOrNull() ?: 0.0
