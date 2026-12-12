package me.zdziszkee.database.api

import io.prometheus.metrics.exporter.httpserver.HTTPServer
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics
import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.MetricSnapshots
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.execution.Executor
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.frontend.Lexer
import me.zdziszkee.database.frontend.Parser
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.frontend.syntax.bind
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.io.path.Path as kotlinPath

private const val NANOSECONDS_PER_MILLISECOND = 1_000_000L
private const val NANOSECONDS_PER_MICROSECOND = 1_000L
private const val STATEMENT_SUMMARY_LIMIT = 200
private const val METRICS_PORT = 9464

class Database(
    private val registry: PrometheusRegistry = PrometheusRegistry(),
) {
    private val catalog = Catalog()
    private val executor = Executor(catalog)
    private val logger: Logger = LoggerFactory.getLogger(Database::class.java)
    private val metrics = Metrics.forRegistry(registry)

    val inTransaction: Boolean get() = executor.inTransaction

    fun execute(sql: String): List<Query> {
        val statements =
            try {
                Parser(Lexer(sql).tokenize()).parse()
            } catch (exception: Failure) {
                metrics.parseError()
                throw exception
            }
        return statements.map { executeStatement(it) }
    }

    fun prepare(sql: String): Prepared {
        val parser = Parser(Lexer(sql).tokenize(), allowPlaceholders = true)
        val statements =
            try {
                parser.parse()
            } catch (exception: Failure) {
                metrics.parseError()
                throw exception
            }
        val statement = statements.singleOrNull() ?: throw Failure("Prepared statement must contain exactly one statement")
        if (statement !is Statement.Insert &&
            statement !is Statement.Update &&
            statement !is Statement.Delete &&
            statement !is Statement.Query
        ) {
            throw Failure("Only INSERT, UPDATE, DELETE and SELECT statements can be prepared")
        }
        return Prepared(this, statement, parser.parameterCount)
    }

    internal fun executePrepared(
        statement: Statement,
        expected: Int,
        arguments: List<Value>,
    ): Query =
        executeStatement(statement) { bound ->
            if (arguments.size != expected) throw Failure("Expected $expected parameter(s), got ${arguments.size}")
            bound.bind(arguments)
        }

    private fun executeStatement(
        statement: Statement,
        transform: (Statement) -> Statement = { it },
    ): Query {
        val kind = statement.kind()
        val target = (statement as? Statement.Insert)?.let { catalog.tableOrNull(it.table) }
        val prior = target?.rows?.size ?: 0
        val summary = statement.summary()
        val name = statement.targetName()
        val startedFields = mutableListOf("operation" to kind, "statement" to summary)
        name?.let { startedFields += "target" to it }
        withLogFields(*startedFields.toTypedArray()) {
            logger.debug("Executing {} statement: {}", kind, summary)
        }
        val start = System.nanoTime()
        var succeeded = false
        var rows: Int? = null
        var failure: RuntimeException? = null
        try {
            val result = executor.execute(transform(statement))
            succeeded = true
            rows = (result as? Command)?.message?.affectedCount()
            return when (result) {
                is Rows -> Rows(result.columns, Count(result) { metrics.row(kind) })
                is Command -> result
            }
        } catch (exception: RuntimeException) {
            failure = exception
            throw exception
        } finally {
            val nanos = System.nanoTime() - start
            val elapsed = nanos / NANOSECONDS_PER_MILLISECOND
            metrics.statement(kind, succeeded)
            metrics.duration(kind, elapsed, succeeded)
            val inserted = target?.let { it.rows.size - prior }
            inserted?.let { metrics.inserted(it) }
            rows?.let { metrics.affected(kind, it) }
            metrics.table(catalog.tableCount)
            val duration = durationText(nanos)
            val fields =
                mutableListOf(
                    "operation" to kind,
                    "status" to if (succeeded) "success" else "error",
                    "duration_ms" to duration,
                    "statement" to summary,
                )
            name?.let { fields += "target" to it }
            (rows ?: inserted)?.let { fields += "rows" to it.toString() }
            val error = failure?.let { "${it.javaClass.simpleName}: ${it.message}" }
            error?.let { fields += "error" to it }
            withLogFields(*fields.toTypedArray()) {
                if (error == null) {
                    logger.debug("Executed {} statement in {} ms", kind, duration)
                } else {
                    logger.debug("Failed {} statement in {} ms: {}", kind, duration, error)
                }
            }
        }
    }

    fun startMetrics(port: Int = METRICS_PORT): HTTPServer {
        JvmMetrics.builder().register(registry)
        return HTTPServer
            .builder()
            .port(port)
            .registry(registry)
            .buildAndStart()
    }

    fun saveTo(path: Path) {
        check(!executor.inTransaction) { "Cannot save while a transaction is in progress" }
        val target = path.toAbsolutePath()
        val directory = target.parent ?: kotlinPath(".").toAbsolutePath()
        directory.createDirectories()
        val temporary = createTempFile(directory, "database", ".tmp")
        try {
            temporary.writeText(Dump.render(catalog))
            move(temporary, target)
        } finally {
            temporary.deleteIfExists()
        }
    }

    fun loadFrom(path: Path) {
        if (!path.exists()) return
        execute(path.readText())
    }

    private fun move(
        source: Path,
        target: Path,
    ) {
        try {
            source.moveTo(target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (exception: AtomicMoveNotSupportedException) {
            logger.warn("Atomic move not supported, falling back to a plain replace", exception)
            source.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    internal fun scrape(): MetricSnapshots = registry.scrape()
}

private val WHITESPACE = Regex("\\s+")

// One-line, length-capped rendering of what is about to execute. Prepared
// statements render their placeholders, never the bound values.
private fun Statement.summary(): String {
    val flattened = toString().replace(WHITESPACE, " ")
    return if (flattened.length <= STATEMENT_SUMMARY_LIMIT) flattened else flattened.take(STATEMENT_SUMMARY_LIMIT) + "…"
}

private fun Statement.targetName(): String? =
    when (this) {
        is Statement.Create -> name
        is Statement.CreateIndex -> name
        is Statement.DropTable -> name
        is Statement.DropIndex -> name
        is Statement.Reindex -> name
        is Statement.Insert -> table
        is Statement.Select -> from?.name
        is Statement.Compound -> first.from?.name
        is Statement.WithQuery -> null
        is Statement.Update -> table
        is Statement.Delete -> table
        is Statement.AlterTable -> table
        is Statement.CreateView -> name
        is Statement.DropView -> name
        is Statement.CreateTrigger -> name
        is Statement.DropTrigger -> name
        is Statement.Begin -> null
        is Statement.Commit -> null
        is Statement.Rollback -> null
        is Statement.Savepoint -> name
        is Statement.ReleaseSavepoint -> name
        is Statement.RollbackToSavepoint -> name
    }

private val ROW_COUNT = Regex("""(\d+) row\(s\)""")

// Affected-row count from a Command message ("2 row(s) updated", upserts
// "1 row(s) inserted, 2 row(s) updated" -> 3); null when the message carries none.
private fun String.affectedCount(): Int? {
    val matches = ROW_COUNT.findAll(this).toList()
    return if (matches.isEmpty()) null else matches.sumOf { it.groupValues[1].toInt() }
}

private fun durationText(nanos: Long): String {
    val millis = nanos / NANOSECONDS_PER_MILLISECOND
    val micros = (nanos % NANOSECONDS_PER_MILLISECOND) / NANOSECONDS_PER_MICROSECOND
    return "$millis.${micros.toString().padStart(3, '0')}"
}

private fun withLogFields(
    vararg fields: Pair<String, String>,
    block: () -> Unit,
) {
    fields.forEach { (key, value) -> MDC.put(key, value) }
    try {
        block()
    } finally {
        fields.forEach { (key, _) -> MDC.remove(key) }
    }
}

private fun Statement.kind(): String =
    when (this) {
        is Statement.Create,
        is Statement.CreateIndex,
        is Statement.CreateTrigger,
        is Statement.DropTrigger,
        is Statement.Reindex,
        is Statement.DropTable,
        is Statement.DropIndex,
        is Statement.AlterTable,
        is Statement.CreateView,
        is Statement.DropView,
        -> dataDefinition()

        is Statement.Insert,
        is Statement.Select,
        is Statement.Compound,
        is Statement.WithQuery,
        is Statement.Update,
        is Statement.Delete,
        -> dataManipulation()

        is Statement.Begin,
        is Statement.Commit,
        is Statement.Rollback,
        is Statement.Savepoint,
        is Statement.ReleaseSavepoint,
        is Statement.RollbackToSavepoint,
        -> transaction()
    }

private fun Statement.dataDefinition(): String =
    when (this) {
        is Statement.Create -> "create_table"
        is Statement.CreateIndex -> "create_index"
        is Statement.CreateTrigger -> "create_trigger"
        is Statement.DropTrigger -> "drop_trigger"
        is Statement.Reindex -> "reindex"
        is Statement.DropTable -> "drop_table"
        is Statement.DropIndex -> "drop_index"
        is Statement.AlterTable -> "alter_table"
        is Statement.CreateView -> "create_view"
        is Statement.DropView -> "drop_view"
        else -> error("Unexpected DDL statement: $this")
    }

private fun Statement.dataManipulation(): String =
    when (this) {
        is Statement.Insert -> "insert"
        is Statement.Select -> "select"
        is Statement.Compound -> "select"
        is Statement.WithQuery -> "select"
        is Statement.Update -> "update"
        is Statement.Delete -> "delete"
        else -> error("Unexpected DML statement: $this")
    }

private fun Statement.transaction(): String =
    when (this) {
        is Statement.Begin -> "begin"
        is Statement.Commit -> "commit"
        is Statement.Rollback -> "rollback"
        is Statement.Savepoint -> "savepoint"
        is Statement.ReleaseSavepoint -> "release_savepoint"
        is Statement.RollbackToSavepoint -> "rollback_to_savepoint"
        else -> error("Unexpected transaction statement: $this")
    }

private class Count(
    private val source: Iterator<Row>,
    private val onRow: () -> Unit,
) : Iterator<Row> {
    override fun hasNext(): Boolean = source.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return source.next().also { onRow() }
    }
}
