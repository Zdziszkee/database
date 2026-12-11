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

private const val NANOSECONDS_PER_MILLISECOND = 1_000_000L
private const val METRICS_PORT = 9464

class Database(
    private val registry: PrometheusRegistry = PrometheusRegistry(),
) {
    private val catalog = Catalog()
    private val executor = Executor(catalog)
    private val logger: Logger = LoggerFactory.getLogger(Database::class.java)
    private val metrics = Metrics(registry)

    val inTransaction: Boolean get() = executor.inTransaction

    fun execute(sql: String): List<Query> {
        val statements =
            try {
                Parser(Lexer(sql).tokenize()).parse()
            } catch (exception: Failure) {
                metrics.parseError()
                throw exception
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
                is Rows -> Rows(result.columns, Count(result) { metrics.row(kind) })
                is Command -> result
            }
        } finally {
            val elapsed = (System.nanoTime() - start) / NANOSECONDS_PER_MILLISECOND
            metrics.statement(kind, succeeded)
            metrics.duration(kind, elapsed)
            target?.let { metrics.inserted(it.rows.size - prior) }
            metrics.table(catalog.tableCount)
            logger.debug("Executed {} statement in {} ms", kind, elapsed)
        }
    }

    fun startMetrics(): AutoCloseable {
        JvmMetrics.builder().register(registry)
        return HTTPServer
            .builder()
            .port(METRICS_PORT)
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

private fun Statement.kind(): String =
    when (this) {
        is Statement.Create,
        is Statement.CreateIndex,
        is Statement.CreateTrigger,
        is Statement.DropTrigger,
        is Statement.Truncate,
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
        is Statement.Truncate -> "truncate_table"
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
