package me.zdziszkee.database.api

import io.opentelemetry.semconv.DbAttributes
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.data.Row
import me.zdziszkee.database.engine.Executor
import me.zdziszkee.database.sql.Lexer
import me.zdziszkee.database.sql.Parser
import me.zdziszkee.database.sql.ast.Statement
import me.zdziszkee.database.telemetry.Telemetry
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private const val NANOS_PER_MILLI = 1_000_000L

class Database(
    private val telemetry: Telemetry = Telemetry.disabled(),
) {
    private val catalog = Catalog()
    private val executor = Executor(catalog, telemetry.openTelemetry)
    private val logger: Logger = LoggerFactory.getLogger(Database::class.java)

    fun execute(sql: String): List<Query> =
        telemetry.span(
            "db.execute",
            configure = {
                setAttribute(DbAttributes.DB_SYSTEM_NAME, "subq")
                setAttribute(DbAttributes.DB_QUERY_TEXT, sql)
            },
        ) {
            val statements = Parser(Lexer(sql).tokenize()).parseStatements()
            statements.map(::executeStatement)
        }

    private fun executeStatement(statement: Statement): Query {
        val kind = statement.kind()
        logger.debug("Executing {} statement", kind)
        return telemetry.span(
            "db.statement.$kind",
            configure = {
                setAttribute(DbAttributes.DB_SYSTEM_NAME, "subq")
                setAttribute(DbAttributes.DB_OPERATION_NAME, kind)
            },
        ) {
            val startedAt = System.nanoTime()
            try {
                val result = executor.execute(statement)
                telemetry.recordStatement(kind)
                when (result) {
                    is Rows -> Rows(result.columns, Count(result) { telemetry.recordRow() })
                    is Command -> result
                }
            } finally {
                val elapsedMillis = (System.nanoTime() - startedAt) / NANOS_PER_MILLI
                telemetry.recordStatementDuration(kind, elapsedMillis)
                logger.debug("Executed {} statement in {} ms", kind, elapsedMillis)
            }
        }
    }
}

private fun Statement.kind(): String =
    when (this) {
        is Statement.Create -> "create_table"
        is Statement.Insert -> "insert"
        is Statement.Select -> "select"
    }

/** Counts rows as the caller consumes them, feeding the `db.rows.returned` metric. */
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
