package me.zdziszkee.database.exec

import me.zdziszkee.database.api.QueryResult
import me.zdziszkee.database.api.RowIterator
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.ColumnType
import me.zdziszkee.database.data.Row
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.SqlException
import me.zdziszkee.database.sql.ast.ColumnExpression
import me.zdziszkee.database.sql.ast.CreateTableStatement
import me.zdziszkee.database.sql.ast.Expression
import me.zdziszkee.database.sql.ast.InsertStatement
import me.zdziszkee.database.sql.ast.PrintExpressionVisitor
import me.zdziszkee.database.sql.ast.RowContext
import me.zdziszkee.database.sql.ast.SelectItem
import me.zdziszkee.database.sql.ast.SelectStatement
import me.zdziszkee.database.sql.ast.Statement
import me.zdziszkee.database.sql.ast.asBool

class Executor(
    private val catalog: Catalog,
) {
    fun execute(statement: Statement): QueryResult =
        when (statement) {
            is CreateTableStatement -> createTable(statement)
            is InsertStatement -> insert(statement)
            is SelectStatement -> select(statement)
        }

    private fun createTable(statement: CreateTableStatement): QueryResult {
        catalog.createTable(statement.name, statement.columns.map { (name, type) -> Column(name, type) })
        return QueryResult.Command("Table '${statement.name}' created")
    }

    private fun insert(statement: InsertStatement): QueryResult {
        val table = catalog.table(statement.table)
        val targetColumns =
            statement.columns?.map { name ->
                val index = table.columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                if (index < 0) throw SqlException("Unknown column: $name")
                index
            } ?: table.columns.indices.toList()

        statement.rows.forEach { expressions ->
            if (expressions.size != targetColumns.size) {
                throw SqlException("Expected ${targetColumns.size} values, got ${expressions.size}")
            }
            val values = MutableList<Value?>(table.columns.size) { null }
            expressions.forEachIndexed { position, expression ->
                val column = table.columns[targetColumns[position]]
                val value = expression.evaluate(RowContext(emptyList(), Row(emptyList())))
                values[targetColumns[position]] = coerce(value, column)
            }
            table.rows += Row(values.map { it ?: Value.NullValue })
        }
        return QueryResult.Command("${statement.rows.size} row(s) inserted")
    }

    private fun coerce(
        value: Value,
        column: Column,
    ): Value =
        when {
            value is Value.NullValue -> value
            column.type == ColumnType.INT && value is Value.IntValue -> value
            column.type == ColumnType.TEXT && value is Value.TextValue -> value
            else -> throw SqlException("Column '${column.name}' expects ${column.type}, got $value")
        }

    private fun select(statement: SelectStatement): QueryResult {
        val table = catalog.table(statement.table)
        val where = statement.where
        val source: RowIterator =
            if (where == null) {
                TableScanIterator(table.rows)
            } else {
                FilterIterator(TableScanIterator(table.rows)) { row ->
                    where.evaluate(RowContext(table.columnNames, row)).asBool("WHERE")
                }
            }

        val columnNames = mutableListOf<String>()
        val projectors = mutableListOf<(Row) -> Value>()
        statement.projection.forEach { item ->
            when (item) {
                is SelectItem.Star -> {
                    table.columns.forEachIndexed { index, column ->
                        columnNames += column.name
                        projectors += { row -> row.values[index] }
                    }
                }

                is SelectItem.Expr -> {
                    columnNames += item.alias ?: item.expression.label()
                    projectors += { row -> item.expression.evaluate(RowContext(table.columnNames, row)) }
                }
            }
        }
        val rows = ProjectionIterator(source) { row -> Row(projectors.map { it(row) }) }
        return QueryResult.Rows(columnNames, rows)
    }

    private fun Expression.label(): String = if (this is ColumnExpression) name else accept(PrintExpressionVisitor())
}
