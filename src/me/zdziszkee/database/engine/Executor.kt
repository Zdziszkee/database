package me.zdziszkee.database.engine

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanBuilder
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.semconv.DbAttributes
import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.data.Row
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.ColumnType
import me.zdziszkee.database.sql.SqlException
import me.zdziszkee.database.sql.ast.Expression
import me.zdziszkee.database.sql.ast.RowContext
import me.zdziszkee.database.sql.ast.Statement
import me.zdziszkee.database.sql.ast.asBool

// OTel span names are free-form strings: the semantic conventions only define attribute
// keys, not names, so the engine keeps its span names in one closed set.
private enum class EngineSpan(
    val spanName: String,
) {
    Create("db.create"),
    Insert("db.insert"),
    Scan("db.scan"),
    Filter("db.filter"),
    Project("db.project"),
}

internal class Executor(
    private val catalog: Catalog,
    openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
) {
    private val tracer: Tracer = openTelemetry.getTracer(Executor::class.java.packageName)

    fun execute(statement: Statement): Query =
        when (statement) {
            is Statement.Create -> create(statement)
            is Statement.Insert -> insert(statement)
            is Statement.Select -> select(statement)
        }

    private fun create(statement: Statement.Create): Query =
        tracer.traced(
            EngineSpan.Create.spanName,
            configure = { setAttribute(DbAttributes.DB_COLLECTION_NAME, statement.name) },
        ) {
            catalog.createTable(statement.name, statement.columns.map { (name, type) -> Column(name, type) })
            Command("Table '${statement.name}' created")
        }

    private fun insert(statement: Statement.Insert): Query =
        tracer.traced(
            EngineSpan.Insert.spanName,
            configure = { setAttribute(DbAttributes.DB_COLLECTION_NAME, statement.table) },
        ) {
            val table = catalog.table(statement.table)
            val targetColumns =
                statement.columns?.map { name ->
                    val index = table.columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                    if (index < 0) throw SqlException("Unknown column: $name")
                    index
                } ?: table.columns.indices.toList()

            val emptyContext = RowContext(emptyList(), Row(emptyList()))
            statement.rows.forEach { expressions ->
                if (expressions.size != targetColumns.size) {
                    throw SqlException("Expected ${targetColumns.size} values, got ${expressions.size}")
                }
                val values = MutableList<Value>(table.columns.size) { Value.Null }
                expressions.forEachIndexed { position, expression ->
                    val column = table.columns[targetColumns[position]]
                    values[targetColumns[position]] = coerce(expression.evaluate(emptyContext), column)
                }
                table.addRow(Row(values))
            }
            Command("${statement.rows.size} row(s) inserted")
        }

    private fun coerce(
        value: Value,
        column: Column,
    ): Value =
        when {
            value is Value.Null -> value
            column.type == ColumnType.INT && value is Value.Int -> value
            column.type == ColumnType.TEXT && value is Value.Text -> value
            else -> throw SqlException("Column '${column.name}' expects ${column.type}, got $value")
        }

    private fun select(statement: Statement.Select): Query {
        val table = catalog.table(statement.table)
        val where = statement.where
        val scan: Iterator<Row> =
            Traced(
                tracer
                    .spanBuilder(EngineSpan.Scan.spanName)
                    .setAttribute(DbAttributes.DB_COLLECTION_NAME, statement.table)
                    .startSpan(),
                Scan(table.rows),
            )
        val source: Iterator<Row> =
            if (where == null) {
                scan
            } else {
                Traced(
                    tracer.spanBuilder(EngineSpan.Filter.spanName).startSpan(),
                    Filter(scan) { row ->
                        where.evaluate(RowContext(table.columnNames, row)).asBool("WHERE")
                    },
                )
            }

        val columnNames = mutableListOf<String>()
        val projectors = mutableListOf<(Row) -> Value>()
        statement.projection.forEach { item ->
            when (item) {
                is Statement.Item.Star -> {
                    table.columns.forEachIndexed { index, column ->
                        columnNames += column.name
                        projectors += { row -> row.values[index] }
                    }
                }

                is Statement.Item.Expr -> {
                    columnNames += item.alias ?: item.expression.label()
                    projectors += { row -> item.expression.evaluate(RowContext(table.columnNames, row)) }
                }
            }
        }
        return Rows(
            columnNames.toList(),
            Traced(
                tracer.spanBuilder(EngineSpan.Project.spanName).startSpan(),
                Project(source) { row -> Row(projectors.map { it(row) }) },
            ),
        )
    }

    private fun Expression.label(): String = if (this is Expression.Column) name else accept(Expression.Printer())
}

@Suppress("TooGenericExceptionCaught") // Every failure must be recorded on the span and rethrown.
private inline fun <T> Tracer.traced(
    name: String,
    configure: SpanBuilder.() -> Unit = {},
    block: Span.() -> T,
): T {
    val span = spanBuilder(name).apply(configure).startSpan()
    return span.makeCurrent().use {
        try {
            span.block().also { span.setStatus(StatusCode.OK) }
        } catch (error: Throwable) {
            span.setStatus(StatusCode.ERROR, error.message ?: error::class.simpleName ?: "error")
            span.recordException(error)
            throw error
        } finally {
            span.end()
        }
    }
}
