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
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.storage.Row
import org.slf4j.Logger
import org.slf4j.LoggerFactory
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

private const val NANOS_PER_MILLI = 1_000_000L
private const val METRICS_PORT = 9464

/**
 * The public facade over the parser and engine.
 *
 * Metrics are recorded with the Prometheus Java client in [registry]; call [startMetrics] to
 * expose them over HTTP for Prometheus to scrape. Logs are shipped to Loki by the Logback
 * appender configured in `logback.xml`.
 */
class Database(
    private val registry: PrometheusRegistry = PrometheusRegistry(),
) {
    private val catalog = Catalog()
    private val executor = Executor(catalog)
    private val logger: Logger = LoggerFactory.getLogger(Database::class.java)
    private val metrics = Metrics(registry)

    /** Whether an explicit BEGIN transaction is open. */
    val inTransaction: Boolean get() = executor.inTransaction

    fun execute(sql: String): List<Query> {
        val statements =
            try {
                Parser(Lexer(sql).tokenize()).parse()
            } catch (e: Failure) {
                metrics.recordParseError()
                throw e
            }
        return statements.map(::execute)
    }

    private fun execute(statement: Statement): Query {
        val kind = statement.kind()
        val target = (statement as? Statement.Insert)?.let { catalog.tableOrNull(it.table) }
        val prior = target?.rows?.size ?: 0
        logger.debug("Executing {} statement", kind)
        val start = System.nanoTime()
        var succeeded = false
        try {
            val result = executor.execute(statement)
            succeeded = true
            return when (result) {
                is Rows -> Rows(result.columns, Count(result) { metrics.recordRow(kind) })
                is Command -> result
            }
        } finally {
            val elapsed = (System.nanoTime() - start) / NANOS_PER_MILLI
            metrics.recordStatement(kind, succeeded)
            metrics.recordStatementDuration(kind, elapsed)
            target?.let { metrics.recordInsertedRows(it.rows.size - prior) }
            metrics.recordTables(catalog.tableCount)
            logger.debug("Executed {} statement in {} ms", kind, elapsed)
        }
    }

    /**
     * Serves this database's metrics for Prometheus on [METRICS_PORT], together with the
     * out-of-the-box JVM metrics. Closing the returned handle stops the server.
     */
    fun startMetrics(): AutoCloseable {
        JvmMetrics.builder().register(registry)
        return HTTPServer
            .builder()
            .port(METRICS_PORT)
            .registry(registry)
            .buildAndStart()
    }

    /** Writes the catalog as a replayable SQL script, replacing [path] atomically. */
    fun saveTo(path: Path) {
        check(!executor.inTransaction) { "Cannot save while a transaction is in progress" }
        val target = path.toAbsolutePath()
        val directory = target.parent ?: kotlinPath(".").toAbsolutePath()
        directory.createDirectories()
        val temporary = createTempFile(directory, "subq", ".tmp")
        try {
            temporary.writeText(Dump.render(catalog))
            move(temporary, target)
        } finally {
            temporary.deleteIfExists()
        }
    }

    /** Replays a SQL script written by [saveTo]; a missing file is treated as an empty database. */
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
        } catch (e: AtomicMoveNotSupportedException) {
            logger.warn("Atomic move not supported, falling back to a plain replace", e)
            source.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    internal fun scrape(): MetricSnapshots = registry.scrape()
}

private fun Statement.kind(): String =
    when (this) {
        is Statement.Create,
        is Statement.CreateIndex,
        is Statement.DropTable,
        is Statement.DropIndex,
        is Statement.AlterTable,
        is Statement.CreateView,
        is Statement.DropView,
        -> ddl()

        is Statement.Insert,
        is Statement.Select,
        is Statement.Compound,
        is Statement.Update,
        is Statement.Delete,
        -> dml()

        is Statement.Begin,
        is Statement.Commit,
        is Statement.Rollback,
        is Statement.Savepoint,
        is Statement.ReleaseSavepoint,
        is Statement.RollbackToSavepoint,
        -> transaction()
    }

private fun Statement.ddl(): String =
    when (this) {
        is Statement.Create -> "create_table"
        is Statement.CreateIndex -> "create_index"
        is Statement.DropTable -> "drop_table"
        is Statement.DropIndex -> "drop_index"
        is Statement.AlterTable -> "alter_table"
        is Statement.CreateView -> "create_view"
        is Statement.DropView -> "drop_view"
        else -> error("Unexpected DDL statement: $this")
    }

private fun Statement.dml(): String =
    when (this) {
        is Statement.Insert -> "insert"
        is Statement.Select -> "select"
        is Statement.Compound -> "select"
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

/** Counts rows as the caller consumes them, feeding the `db_rows_returned` metric. */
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
