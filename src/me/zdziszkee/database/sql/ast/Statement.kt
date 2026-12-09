package me.zdziszkee.database.sql.ast

import me.zdziszkee.database.sql.ColumnType

sealed interface Statement {
    data class Create(
        val name: String,
        val columns: List<Column>,
    ) : Statement

    data class Insert(
        val table: String,
        val columns: List<String>?,
        val rows: List<List<Expression>>,
    ) : Statement

    data class Select(
        val projection: List<Item>,
        val table: String,
        val where: Expression?,
    ) : Statement

    /** A column declared in CREATE TABLE. */
    data class Column(
        val name: String,
        val type: ColumnType,
    )

    sealed interface Item {
        data object Star : Item

        data class Expr(
            val expression: Expression,
            val alias: String?,
        ) : Item
    }
}
