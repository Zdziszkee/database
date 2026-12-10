package me.zdziszkee.database.api

import io.prometheus.metrics.exporter.httpserver.HTTPServer
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics
import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.MetricSnapshots
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.execution.Executor
import me.zdziszkee.database.frontend.Lexer
import me.zdziszkee.database.frontend.Parser
import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.storage.Row
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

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
                Parser(Lexer(sql).tokenize()).parseStatements()
            } catch (e: SqlException) {
                metrics.recordParseError()
                throw e
            }
        return statements.map(::executeStatement)
    }

    private fun executeStatement(statement: Statement): Query {
        val kind = statement.kind()
        val insertTarget = (statement as? Statement.Insert)?.let { catalog.tableOrNull(it.table) }
        val rowsBeforeInsert = insertTarget?.rows?.size ?: 0
        logger.debug("Executing {} statement", kind)
        val startedAt = System.nanoTime()
        var succeeded = false
        try {
            val result = executor.execute(statement)
            succeeded = true
            return when (result) {
                is Rows -> Rows(result.columns, Count(result) { metrics.recordRow(kind) })
                is Command -> result
            }
        } finally {
            val elapsedMillis = (System.nanoTime() - startedAt) / NANOS_PER_MILLI
            metrics.recordStatement(kind, succeeded)
            metrics.recordStatementDuration(kind, elapsedMillis)
            insertTarget?.let { metrics.recordInsertedRows(it.rows.size - rowsBeforeInsert) }
            metrics.recordTables(catalog.tableCount)
            logger.debug("Executed {} statement in {} ms", kind, elapsedMillis)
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
        val directory = target.parent ?: Path.of(".").toAbsolutePath()
        Files.createDirectories(directory)
        val temporary = Files.createTempFile(directory, "subq", ".tmp")
        try {
            Files.writeString(temporary, SqlDump.dump(catalog))
            move(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Replays a SQL script written by [saveTo]; a missing file is treated as an empty database. */
    fun loadFrom(path: Path) {
        if (!Files.exists(path)) return
        execute(Files.readString(path))
    }

    private fun move(
        source: Path,
        target: Path,
    ) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            logger.warn("Atomic move not supported, falling back to a plain replace", e)
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    internal fun scrape(): MetricSnapshots = registry.scrape()
}

private fun Statement.kind(): String =
    when (this) {
        is Statement.Create -> "create_table"
        is Statement.CreateIndex -> "create_index"
        is Statement.DropTable -> "drop_table"
        is Statement.DropIndex -> "drop_index"
        is Statement.Insert -> "insert"
        is Statement.Select -> "select"
        is Statement.Update -> "update"
        is Statement.Delete -> "delete"
        is Statement.Begin -> "begin"
        is Statement.Commit -> "commit"
        is Statement.Rollback -> "rollback"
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
