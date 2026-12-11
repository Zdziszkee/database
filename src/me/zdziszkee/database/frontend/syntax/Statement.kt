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
        val unique: Boolean = false,
    ) : Statement

    data class DropTable(
        val name: String,
        val ifExists: Boolean = false,
    ) : Statement

    data class DropIndex(
        val name: String,
        val ifExists: Boolean = false,
    ) : Statement

    data class Reindex(
        val name: String? = null,
    ) : Statement

    data class Insert(
        val table: String,
        val columns: List<String>?,
        val rows: List<List<Expression>> = emptyList(),
        val query: Query? = null,
        val replace: Boolean = false,
    ) : Statement

    sealed interface Query

    data class Select(
        val projection: List<Item>,
        val from: TableReference? = null,
        val joins: List<Join> = emptyList(),
        val where: Expression? = null,
        val groupBy: List<Expression> = emptyList(),
        val orderBy: List<OrderItem> = emptyList(),
        val limit: Int? = null,
        val distinct: Boolean = false,
        val having: Expression? = null,
        val offset: Int = 0,
    ) : Statement,
        Query

    data class Compound(
        val first: Select,
        val operations: List<Operation> = emptyList(),
        val orderBy: List<OrderItem> = emptyList(),
        val limit: Int? = null,
        val offset: Int = 0,
    ) : Statement,
        Query

    data class Cte(
        val name: String,
        val columns: List<String>? = null,
        val query: Query,
    )

    data class WithQuery(
        val ctes: List<Cte>,
        val query: Query,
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
        val ifExists: Boolean = false,
    ) : Statement

    enum class TriggerTiming {
        BEFORE,
        AFTER,
    }

    enum class TriggerEvent {
        INSERT,
        UPDATE,
        DELETE,
    }

    data class CreateTrigger(
        val name: String,
        val timing: TriggerTiming = TriggerTiming.BEFORE,
        val event: TriggerEvent,
        val table: String,
        val columns: List<String>? = null,
        val condition: Expression? = null,
        val body: List<Statement> = emptyList(),
    ) : Statement

    data class DropTrigger(
        val name: String,
        val ifExists: Boolean = false,
    ) : Statement

    data class Truncate(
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
        val joinedHead: TableReference? = null,
        val joinedJoins: List<Join> = emptyList(),
    )

    data class Join(
        val table: TableReference,
        val on: Expression? = null,
        val type: JoinType = JoinType.INNER,
        val using: List<String>? = null,
        val natural: Boolean = false,
        val comma: Boolean = false,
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
        val nullsFirst: Boolean? = null,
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
        is Statement.WithQuery -> withQueryToSql(this)
    }

private fun withQueryToSql(withQuery: Statement.WithQuery): String {
    val [ctes, query] = withQuery
    val definitions =
        ctes.joinToString(", ") { cte ->
            val [name, columns, cteQuery] = cte
            val columnList = columns?.let { " (${it.joinToString(", ")})" } ?: ""
            "$name$columnList AS (${cteQuery.toSql()})"
        }
    return "WITH $definitions ${query.toSql()}"
}

private fun selectToSql(select: Statement.Select): String =
    buildString {
        val [projection, from, joins, where, groupBy, orderBy, limit, distinct, having, offset] = select
        append("SELECT ")
        if (distinct) append("DISTINCT ")
        append(projection.joinToString(", ") { projectionItemToSql(it) })
        from?.let {
            append(" FROM ")
            append(tableReferenceToSql(it))
        }
        joins.forEach {
            if (!it.comma) append(" ")
            append(joinToSql(it))
        }
        where?.let {
            append(" WHERE ")
            append(expressionToSql(it))
        }
        if (groupBy.isNotEmpty()) {
            append(" GROUP BY ")
            append(groupBy.joinToString(", ") { expressionToSql(it) })
        }
        having?.let {
            append(" HAVING ")
            append(expressionToSql(it))
        }
        append(orderByToSql(orderBy))
        append(limitToSql(limit, offset))
    }

private fun compoundToSql(compound: Statement.Compound): String =
    buildString {
        val [first, operations, orderBy, limit, offset] = compound
        append(selectToSql(first))
        operations.forEach { [operator, all, select] ->
            append(" ")
            append(operator.name)
            append(if (all) " ALL " else " DISTINCT ")
            append(selectToSql(select))
        }
        append(orderByToSql(orderBy))
        append(limitToSql(limit, offset))
    }

private fun projectionItemToSql(item: Statement.Item): String =
    when (item) {
        is Statement.Item.Star -> {
            "*"
        }

        is Statement.Item.Expression -> {
            val [itemExpression, alias] = item
            val expression = expressionToSql(itemExpression)
            if (alias == null) expression else "$expression AS $alias"
        }
    }

private fun tableReferenceToSql(tableReference: Statement.TableReference): String {
    val [name, alias, subquery, joinedHead, joinedJoins] = tableReference
    val body =
        when {
            subquery != null -> {
                "(${subquery.toSql()})"
            }

            joinedHead != null -> {
                buildString {
                    append("(")
                    append(tableReferenceToSql(joinedHead))
                    joinedJoins.forEach { join ->
                        if (!join.comma) append(" ")
                        append(joinToSql(join))
                    }
                    append(")")
                }
            }

            else -> {
                name ?: ""
            }
        }
    return if (alias == null) body else "$body AS $alias"
}

private fun joinToSql(join: Statement.Join): String {
    val [table, on, type, using, natural, comma] = join
    if (comma) return ", ${tableReferenceToSql(table)}"
    val keyword =
        when (type) {
            Statement.JoinType.INNER -> "INNER JOIN"
            Statement.JoinType.LEFT -> "LEFT JOIN"
            Statement.JoinType.RIGHT -> "RIGHT JOIN"
            Statement.JoinType.FULL -> "FULL JOIN"
            Statement.JoinType.CROSS -> "CROSS JOIN"
        }
    val prefix = if (natural) "NATURAL $keyword" else keyword
    return buildString {
        append(prefix)
        append(" ")
        append(tableReferenceToSql(table))
        if (type != Statement.JoinType.CROSS) {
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
        items.joinToString(", ") { [expression, descending, nullsFirst] ->
            val direction = if (descending) " DESC" else ""
            val nulls =
                if (nullsFirst == null) {
                    ""
                } else if (nullsFirst) {
                    " NULLS FIRST"
                } else {
                    " NULLS LAST"
                }
            "${expressionToSql(expression)}$direction$nulls"
        }
    return " ORDER BY $rendered"
}

private fun limitToSql(
    limit: Int?,
    offset: Int = 0,
): String {
    val limitSql = if (limit == null) "" else " LIMIT $limit"
    val offsetSql = if (offset == 0) "" else " OFFSET $offset"
    return limitSql + offsetSql
}

private fun expressionToSql(expression: Expression): String =
    when (expression) {
        is Expression.Literal -> {
            literalToSql(expression.value)
        }

        is Expression.Column -> {
            val [name, qualifier] = expression
            if (qualifier == null) name else "$qualifier.$name"
        }

        is Expression.Function -> {
            functionToSql(expression)
        }

        is Expression.Binary -> {
            val [left, operator, right] = expression
            "(${expressionToSql(left)} ${operator.symbol} ${expressionToSql(right)})"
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
            val [operand, target] = expression
            "CAST(${expressionToSql(operand)} AS $target)"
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
    val [name, functionArguments, star, distinct] = expression
    val arguments =
        if (star) {
            "*"
        } else {
            val rendered = functionArguments.joinToString(", ") { expressionToSql(it) }
            if (distinct) "DISTINCT $rendered" else rendered
        }
    return "${name.uppercase()}($arguments)"
}

private fun isNullToSql(expression: Expression.IsNull): String {
    val [operand, isNegated] = expression
    val negated = if (isNegated) "NOT " else ""
    return "(${expressionToSql(operand)} IS ${negated}NULL)"
}

private fun inToSql(expression: Expression.In): String {
    val [operandExpression, elements, subquery, isNegated] = expression
    val negated = if (isNegated) "NOT " else ""
    val operand = expressionToSql(operandExpression)
    return if (subquery != null) {
        "($operand ${negated}IN (${subquery.toSql()}))"
    } else {
        val rendered = elements.joinToString(", ") { expressionToSql(it) }
        "($operand ${negated}IN ($rendered))"
    }
}

private fun betweenToSql(expression: Expression.Between): String {
    val [operandExpression, lowExpression, highExpression, isNegated] = expression
    val negated = if (isNegated) "NOT " else ""
    val operand = expressionToSql(operandExpression)
    val low = expressionToSql(lowExpression)
    val high = expressionToSql(highExpression)
    return "($operand ${negated}BETWEEN $low AND $high)"
}

private fun likeToSql(expression: Expression.Like): String {
    val [operandExpression, patternExpression, escape, isNegated] = expression
    val negated = if (isNegated) "NOT " else ""
    val operand = expressionToSql(operandExpression)
    val pattern = expressionToSql(patternExpression)
    val suffix = if (escape == null) "" else " ESCAPE ${expressionToSql(escape)}"
    return "($operand ${negated}LIKE $pattern$suffix)"
}

private fun quantifiedToSql(expression: Expression.Quantified): String {
    val [leftExpression, operator, quantifier, query] = expression
    val left = expressionToSql(leftExpression)
    return "($left ${operator.symbol} ${quantifier.name} (${query.toSql()}))"
}

private fun caseToSql(expression: Expression.Case): String =
    buildString {
        val [operand, whens, elseResult] = expression
        append("CASE")
        operand?.let {
            append(" ")
            append(expressionToSql(it))
        }
        whens.forEach { [condition, result] ->
            append(" WHEN ")
            append(expressionToSql(condition))
            append(" THEN ")
            append(expressionToSql(result))
        }
        elseResult?.let {
            append(" ELSE ")
            append(expressionToSql(it))
        }
        append(" END")
    }

private fun scalarFunctionToSql(expression: Expression.ScalarFunction): String {
    val [rawName, arguments] = expression
    return when (val name = rawName.uppercase()) {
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
        is Value.Real -> value.value.toString()
        is Value.Text -> "'${value.value.replace("'", "''")}'"
        is Value.Boolean -> if (value.value) "TRUE" else "FALSE"
        is Value.Null -> "NULL"
        is Value.Blob -> "x'${value.value.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }}'"
        is Value.Date -> "DATE '${value.value}'"
        is Value.Time -> "TIME '${value.value}'"
        is Value.Timestamp -> "TIMESTAMP '${value.value.toString().replace('T', ' ')}'"
    }
