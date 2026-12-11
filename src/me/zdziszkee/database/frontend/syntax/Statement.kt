package me.zdziszkee.database.frontend.syntax

import me.zdziszkee.database.frontend.Type
import me.zdziszkee.database.storage.Value

sealed interface Statement {
    data class Create(
        val name: String,
        val columns: List<Column>,
        val constraints: List<TableConstraint> = emptyList(),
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
        val rows: List<List<Expression>> = emptyList(),
        val query: Query? = null,
    ) : Statement

    sealed interface Query

    data class Select(
        val projection: List<Item>,
        val from: TableReference,
        val joins: List<Join> = emptyList(),
        val where: Expression? = null,
        val groupBy: List<Expression> = emptyList(),
        val orderBy: List<OrderItem> = emptyList(),
        val limit: Int? = null,
        val distinct: Boolean = false,
        val having: Expression? = null,
    ) : Statement,
        Query

    data class Compound(
        val first: Select,
        val operations: List<Operation> = emptyList(),
        val orderBy: List<OrderItem> = emptyList(),
        val limit: Int? = null,
    ) : Statement,
        Query

    data class Operation(
        val operator: SetOperation,
        val all: Boolean,
        val select: Select,
    )

    enum class SetOperation {
        UNION,
        INTERSECT,
        EXCEPT,
    }

    data class Update(
        val table: String,
        val assignments: List<Assignment>,
        val where: Expression?,
        val alias: String? = null,
    ) : Statement

    data class Delete(
        val table: String,
        val where: Expression?,
        val alias: String? = null,
    ) : Statement

    data class AlterTable(
        val table: String,
        val action: Action,
    ) : Statement

    sealed interface Action {
        data class AddColumn(
            val column: Column,
        ) : Action

        data class DropColumn(
            val name: String,
        ) : Action

        data class AddConstraint(
            val constraint: TableConstraint,
        ) : Action

        data class DropConstraint(
            val name: String,
        ) : Action

        data class SetDefault(
            val column: String,
            val expression: Expression?,
        ) : Action
    }

    data class CreateView(
        val name: String,
        val query: Query,
        val columns: List<String>? = null,
    ) : Statement

    data class DropView(
        val name: String,
    ) : Statement

    data object Begin : Statement

    data object Commit : Statement

    data object Rollback : Statement

    data class Savepoint(
        val name: String,
    ) : Statement

    data class ReleaseSavepoint(
        val name: String,
    ) : Statement

    data class RollbackToSavepoint(
        val name: String,
    ) : Statement

    data class TableReference(
        val name: String? = null,
        val alias: String? = null,
        val subquery: Query? = null,
    )

    data class Join(
        val table: TableReference,
        val on: Expression? = null,
        val type: JoinType = JoinType.INNER,
        val using: List<String>? = null,
        val natural: Boolean = false,
    )

    enum class JoinType {
        INNER,
        LEFT,
        RIGHT,
        FULL,
        CROSS,
    }

    data class OrderItem(
        val expression: Expression,
        val descending: Boolean = false,
    )

    data class Assignment(
        val column: String,
        val value: Expression,
    )

    data class Column(
        val name: String,
        val type: Type,
        val constraints: List<ColumnConstraint> = emptyList(),
    )

    sealed interface ColumnConstraint {
        val name: String?
            get() = null

        data class NotNull(
            override val name: String? = null,
        ) : ColumnConstraint

        data class PrimaryKey(
            override val name: String? = null,
        ) : ColumnConstraint

        data class Unique(
            override val name: String? = null,
        ) : ColumnConstraint

        data class DefaultValue(
            val expression: Expression,
        ) : ColumnConstraint

        data class Check(
            val expression: Expression,
        ) : ColumnConstraint

        data class References(
            val table: String,
            val columns: List<String> = emptyList(),
            val onDelete: ReferentialAction? = null,
            val onUpdate: ReferentialAction? = null,
        ) : ColumnConstraint
    }

    sealed interface TableConstraint {
        data class PrimaryKey(
            val columns: List<String>,
            val name: String? = null,
        ) : TableConstraint

        data class Unique(
            val columns: List<String>,
            val name: String? = null,
        ) : TableConstraint

        data class Check(
            val expression: Expression,
            val name: String? = null,
        ) : TableConstraint

        data class ForeignKey(
            val columns: List<String>,
            val referencedTable: String,
            val referencedColumns: List<String>,
            val onDelete: ReferentialAction? = null,
            val onUpdate: ReferentialAction? = null,
            val name: String? = null,
        ) : TableConstraint
    }

    enum class ReferentialAction {
        NO_ACTION,
        RESTRICT,
        CASCADE,
        SET_NULL,
        SET_DEFAULT,
    }

    sealed interface Item {
        data object Star : Item

        data class Expression(
            val expression: me.zdziszkee.database.frontend.syntax.Expression,
            val alias: String?,
        ) : Item
    }
}

internal fun Statement.Query.toSql(): String =
    when (this) {
        is Statement.Select -> selectToSql(this)
        is Statement.Compound -> compoundToSql(this)
    }

private fun selectToSql(select: Statement.Select): String =
    buildString {
        append("SELECT ")
        if (select.distinct) append("DISTINCT ")
        append(select.projection.joinToString(", ") { projectionItemToSql(it) })
        append(" FROM ")
        append(tableReferenceToSql(select.from))
        select.joins.forEach {
            append(" ")
            append(joinToSql(it))
        }
        select.where?.let {
            append(" WHERE ")
            append(expressionToSql(it))
        }
        if (select.groupBy.isNotEmpty()) {
            append(" GROUP BY ")
            append(select.groupBy.joinToString(", ") { expressionToSql(it) })
        }
        select.having?.let {
            append(" HAVING ")
            append(expressionToSql(it))
        }
        append(orderByToSql(select.orderBy))
        append(limitToSql(select.limit))
    }

private fun compoundToSql(compound: Statement.Compound): String =
    buildString {
        append(selectToSql(compound.first))
        compound.operations.forEach { [operator, all, select] ->
            append(" ")
            append(operator.name)
            append(if (all) " ALL " else " DISTINCT ")
            append(selectToSql(select))
        }
        append(orderByToSql(compound.orderBy))
        append(limitToSql(compound.limit))
    }

private fun projectionItemToSql(item: Statement.Item): String =
    when (item) {
        is Statement.Item.Star -> {
            "*"
        }

        is Statement.Item.Expression -> {
            val alias = item.alias
            val expression = expressionToSql(item.expression)
            if (alias == null) expression else "$expression AS $alias"
        }
    }

private fun tableReferenceToSql(tableReference: Statement.TableReference): String {
    val subquery = tableReference.subquery
    val body = if (subquery != null) "(${subquery.toSql()})" else tableReference.name ?: ""
    val alias = tableReference.alias
    return if (alias == null) body else "$body AS $alias"
}

private fun joinToSql(join: Statement.Join): String {
    val keyword =
        when (join.type) {
            Statement.JoinType.INNER -> "INNER JOIN"
            Statement.JoinType.LEFT -> "LEFT JOIN"
            Statement.JoinType.RIGHT -> "RIGHT JOIN"
            Statement.JoinType.FULL -> "FULL JOIN"
            Statement.JoinType.CROSS -> "CROSS JOIN"
        }
    val prefix = if (join.natural) "NATURAL $keyword" else keyword
    val using = join.using
    val on = join.on
    return buildString {
        append(prefix)
        append(" ")
        append(tableReferenceToSql(join.table))
        if (join.type != Statement.JoinType.CROSS) {
            if (using != null) {
                append(" USING (${using.joinToString(", ")})")
            } else if (on != null) {
                append(" ON ")
                append(expressionToSql(on))
            }
        }
    }
}

private fun orderByToSql(items: List<Statement.OrderItem>): String {
    if (items.isEmpty()) return ""
    val rendered =
        items.joinToString(", ") { [expression, descending] ->
            val direction = if (descending) " DESC" else ""
            "${expressionToSql(expression)}$direction"
        }
    return " ORDER BY $rendered"
}

private fun limitToSql(limit: Int?): String = if (limit == null) "" else " LIMIT $limit"

private fun expressionToSql(expression: Expression): String =
    when (expression) {
        is Expression.Literal -> {
            literalToSql(expression.value)
        }

        is Expression.Column -> {
            val qualifier = expression.qualifier
            if (qualifier == null) expression.name else "$qualifier.${expression.name}"
        }

        is Expression.Function -> {
            functionToSql(expression)
        }

        is Expression.Binary -> {
            "(${expressionToSql(expression.left)} ${expression.operator.symbol} ${expressionToSql(expression.right)})"
        }

        is Expression.Not -> {
            "NOT (${expressionToSql(expression.operand)})"
        }

        is Expression.Minus -> {
            "(-${expressionToSql(expression.operand)})"
        }

        is Expression.IsNull -> {
            isNullToSql(expression)
        }

        is Expression.In -> {
            inToSql(expression)
        }

        is Expression.Between -> {
            betweenToSql(expression)
        }

        is Expression.Like -> {
            likeToSql(expression)
        }

        else -> {
            queryExpressionToSql(expression)
        }
    }

private fun queryExpressionToSql(expression: Expression): String =
    when (expression) {
        is Expression.Exists -> {
            "EXISTS (${expression.query.toSql()})"
        }

        is Expression.Subquery -> {
            "(${expression.query.toSql()})"
        }

        is Expression.Quantified -> {
            quantifiedToSql(expression)
        }

        is Expression.Case -> {
            caseToSql(expression)
        }

        is Expression.Cast -> {
            "CAST(${expressionToSql(expression.operand)} AS ${expression.target})"
        }

        is Expression.ScalarFunction -> {
            scalarFunctionToSql(expression)
        }

        is Expression.DefaultValue -> {
            "DEFAULT"
        }

        else -> {
            error("Unsupported expression: $expression")
        }
    }

private fun functionToSql(expression: Expression.Function): String {
    val arguments =
        if (expression.star) {
            "*"
        } else {
            val rendered = expression.arguments.joinToString(", ") { expressionToSql(it) }
            if (expression.distinct) "DISTINCT $rendered" else rendered
        }
    return "${expression.name.uppercase()}($arguments)"
}

private fun isNullToSql(expression: Expression.IsNull): String {
    val negated = if (expression.negated) "NOT " else ""
    return "(${expressionToSql(expression.operand)} IS ${negated}NULL)"
}

private fun inToSql(expression: Expression.In): String {
    val negated = if (expression.negated) "NOT " else ""
    val operand = expressionToSql(expression.operand)
    val subquery = expression.subquery
    return if (subquery != null) {
        "($operand ${negated}IN (${subquery.toSql()}))"
    } else {
        val elements = expression.elements.joinToString(", ") { expressionToSql(it) }
        "($operand ${negated}IN ($elements))"
    }
}

private fun betweenToSql(expression: Expression.Between): String {
    val negated = if (expression.negated) "NOT " else ""
    val operand = expressionToSql(expression.operand)
    val low = expressionToSql(expression.low)
    val high = expressionToSql(expression.high)
    return "($operand ${negated}BETWEEN $low AND $high)"
}

private fun likeToSql(expression: Expression.Like): String {
    val negated = if (expression.negated) "NOT " else ""
    val operand = expressionToSql(expression.operand)
    val pattern = expressionToSql(expression.pattern)
    val escape = expression.escape
    val suffix = if (escape == null) "" else " ESCAPE ${expressionToSql(escape)}"
    return "($operand ${negated}LIKE $pattern$suffix)"
}

private fun quantifiedToSql(expression: Expression.Quantified): String {
    val left = expressionToSql(expression.left)
    return "($left ${expression.operator.symbol} ${expression.quantifier.name} (${expression.query.toSql()}))"
}

private fun caseToSql(expression: Expression.Case): String =
    buildString {
        append("CASE")
        expression.operand?.let {
            append(" ")
            append(expressionToSql(it))
        }
        expression.whens.forEach { [condition, result] ->
            append(" WHEN ")
            append(expressionToSql(condition))
            append(" THEN ")
            append(expressionToSql(result))
        }
        expression.elseResult?.let {
            append(" ELSE ")
            append(expressionToSql(it))
        }
        append(" END")
    }

private fun scalarFunctionToSql(expression: Expression.ScalarFunction): String {
    val arguments = expression.arguments
    return when (val name = expression.name.uppercase()) {
        "SUBSTRING" -> substringToSql(arguments)
        "POSITION" -> positionToSql(arguments)
        "TRIM_BOTH", "TRIM_LEADING", "TRIM_TRAILING" -> trimToSql(name, arguments)
        else -> "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
    }
}

private fun substringToSql(arguments: List<Expression>): String {
    if (arguments.size < 2) return "SUBSTRING(${arguments.joinToString(", ") { expressionToSql(it) }})"
    return buildString {
        append("SUBSTRING(")
        append(expressionToSql(arguments[0]))
        append(" FROM ")
        append(expressionToSql(arguments[1]))
        if (arguments.size > 2) {
            append(" FOR ")
            append(expressionToSql(arguments[2]))
        }
        append(")")
    }
}

private fun positionToSql(arguments: List<Expression>): String {
    if (arguments.size != 2) return "POSITION(${arguments.joinToString(", ") { expressionToSql(it) }})"
    return "POSITION(${expressionToSql(arguments[0])} IN ${expressionToSql(arguments[1])})"
}

private fun trimToSql(
    name: String,
    arguments: List<Expression>,
): String {
    if (arguments.size != 2) return "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
    val mode = name.removePrefix("TRIM_")
    return "TRIM($mode ${expressionToSql(arguments[0])} FROM ${expressionToSql(arguments[1])})"
}

private fun literalToSql(value: Value): String =
    when (value) {
        is Value.Integer -> value.value.toString()
        is Value.Decimal -> value.value.toPlainString()
        is Value.Text -> "'${value.value.replace("'", "''")}'"
        is Value.Boolean -> if (value.value) "TRUE" else "FALSE"
        is Value.Null -> "NULL"
        is Value.Date -> "DATE '${value.value}'"
        is Value.Time -> "TIME '${value.value}'"
        is Value.Timestamp -> "TIMESTAMP '${value.value.toString().replace('T', ' ')}'"
    }
