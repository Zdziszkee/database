package me.zdziszkee.database.api

import io.opentelemetry.api.common.AttributeKey
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.data.Row
import me.zdziszkee.database.exec.Executor
import me.zdziszkee.database.observability.Telemetry
import me.zdziszkee.database.sql.Lexer
import me.zdziszkee.database.sql.Parser
import me.zdziszkee.database.sql.ast.CreateTableStatement
import me.zdziszkee.database.sql.ast.InsertStatement
import me.zdziszkee.database.sql.ast.SelectStatement
import me.zdziszkee.database.sql.ast.Statement
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private val DB_SYSTEM: AttributeKey<String> = AttributeKey.stringKey("db.system.name")
private val DB_OPERATION: AttributeKey<String> = AttributeKey.stringKey("db.operation.name")
private val DB_QUERY: AttributeKey<String> = AttributeKey.stringKey("db.query.text")

class Database(
    private val telemetry: Telemetry = Telemetry.disabled(),
) {
    private val catalog = Catalog()
    private val executor = Executor(catalog)
    private val logger: Logger = LoggerFactory.getLogger(Database::class.java)

    fun execute(sql: String): List<QueryResult> =
        telemetry.span(
            "db.execute",
            configure = {
                setAttribute(DB_SYSTEM, "subq")
                setAttribute(DB_QUERY, sql)
            },
        ) {
            val statements = Parser(Lexer(sql).tokenize()).parseStatements()
            statements.map(::executeStatement)
        }

    private fun executeStatement(statement: Statement): QueryResult {
        val kind = statement.kind()
        logger.debug("Executing {} statement", kind)
        return telemetry.span(
            "db.statement.$kind",
            configure = {
                setAttribute(DB_SYSTEM, "subq")
                setAttribute(DB_OPERATION, kind)
            },
        ) {
            val result = executor.execute(statement)
            telemetry.recordStatement(kind)
            when (result) {
                is QueryResult.Rows -> {
                    QueryResult.Rows(
                        result.columns,
                        CountingRowIterator(result.rows) { telemetry.recordRow() },
                    )
                }

                is QueryResult.Command -> {
                    result
                }
            }
        }
    }
}

private fun Statement.kind(): String =
    when (this) {
        is CreateTableStatement -> "create_table"
        is InsertStatement -> "insert"
        is SelectStatement -> "select"
    }

/** Counts rows as the caller consumes them, feeding the `db.rows.returned` metric. */
private class CountingRowIterator(
    private val delegate: RowIterator,
    private val onRow: () -> Unit,
) : RowIterator {
    override fun hasNext(): Boolean = delegate.hasNext()

    override fun next(): Row = delegate.next().also { onRow() }
}
