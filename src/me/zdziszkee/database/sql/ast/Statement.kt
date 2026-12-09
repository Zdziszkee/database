package me.zdziszkee.database.sql.ast

import me.zdziszkee.database.catalog.ColumnType

sealed interface Statement

data class ColumnDefinition(
    val name: String,
    val type: ColumnType,
)

data class CreateTableStatement(
    val name: String,
    val columns: List<ColumnDefinition>,
) : Statement

data class InsertStatement(
    val table: String,
    val columns: List<String>?,
    val rows: List<List<Expression>>,
) : Statement

data class SelectStatement(
    val projection: List<SelectItem>,
    val table: String,
    val where: Expression?,
) : Statement

sealed interface SelectItem {
    data object Star : SelectItem

    data class Expr(
        val expression: Expression,
        val alias: String?,
    ) : SelectItem
}
