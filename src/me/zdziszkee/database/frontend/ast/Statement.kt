package me.zdziszkee.database.frontend.ast

import me.zdziszkee.database.frontend.ColumnType

sealed interface Statement {
    data class Create(
        val name: String,
        val columns: List<Column>,
    ) : Statement

    data class CreateIndex(
        val name: String,
        val table: String,
        val columns: List<String>,
    ) : Statement

    data class DropTable(
        val name: String,
    ) : Statement

    data class DropIndex(
        val name: String,
    ) : Statement

    data class Insert(
        val table: String,
        val columns: List<String>?,
        val rows: List<List<Expression>>,
    ) : Statement

    data class Select(
        val projection: List<Item>,
        val from: TableRef,
        val joins: List<Join> = emptyList(),
        val where: Expression? = null,
        val groupBy: List<Expression> = emptyList(),
        val orderBy: List<OrderItem> = emptyList(),
        val limit: Int? = null,
    ) : Statement

    data class Update(
        val table: String,
        val assignments: List<Assignment>,
        val where: Expression?,
    ) : Statement

    data class Delete(
        val table: String,
        val where: Expression?,
    ) : Statement

    data object Begin : Statement

    data object Commit : Statement

    data object Rollback : Statement

    /** A table named in FROM, optionally aliased. */
    data class TableRef(
        val name: String,
        val alias: String? = null,
    )

    /** An INNER JOIN; [on] is evaluated against the combined row. */
    data class Join(
        val table: TableRef,
        val on: Expression,
    )

    data class OrderItem(
        val expression: Expression,
        val descending: Boolean = false,
    )

    data class Assignment(
        val column: String,
        val value: Expression,
    )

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
