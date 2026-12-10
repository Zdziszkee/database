package me.zdziszkee.database.frontend.ast

import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value

/** A column in a row's schema, optionally qualified by its table name or alias. */
data class ColumnRef(
    val name: String,
    val qualifier: String? = null,
)

private fun ColumnRef.matches(
    qualifier: String?,
    name: String,
): Boolean =
    this.name.equals(name, ignoreCase = true) &&
        (qualifier == null || this.qualifier.equals(qualifier, ignoreCase = true))

class RowContext(
    val columns: List<ColumnRef>,
    val row: Row,
) {
    fun resolve(
        name: String,
        qualifier: String? = null,
    ): Value {
        val matches = columns.withIndex().filter { (_, column) -> column.matches(qualifier, name) }
        // Unqualified names prefer the projection aliases over source columns of the same name.
        val unqualified = matches.filter { it.value.qualifier == null }
        val candidates = if (qualifier == null && unqualified.isNotEmpty()) unqualified else matches
        val display = if (qualifier == null) name else "$qualifier.$name"
        return when {
            candidates.isEmpty() -> throw SqlException("Unknown column: $display")
            candidates.size > 1 -> throw SqlException("Ambiguous column: $display")
            else -> row.values[candidates.single().index]
        }
    }
}

sealed interface Expression {
    fun <R> accept(visitor: Visitor<R>): R

    fun evaluate(context: RowContext): Value

    data class Literal(
        val value: Value,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitLiteral(this)

        override fun evaluate(context: RowContext): Value = value
    }

    data class Column(
        val name: String,
        val qualifier: String? = null,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitColumn(this)

        override fun evaluate(context: RowContext): Value = context.resolve(name, qualifier)
    }

    /** An aggregate call such as COUNT(*) or SUM(x); evaluated by the grouping executor. */
    data class Function(
        val name: String,
        val arguments: List<Expression>,
        val star: Boolean = false,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitFunction(this)

        override fun evaluate(context: RowContext): Value =
            throw SqlException("Aggregate function '${name.uppercase()}' is only allowed in a grouped SELECT")
    }

    data class Binary(
        val left: Expression,
        val operator: Operator,
        val right: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitBinary(this)

        override fun evaluate(context: RowContext): Value =
            when (operator) {
                Operator.AND -> evaluateAnd(context)
                Operator.OR -> evaluateOr(context)
                Operator.EQ -> equality(context, negated = false)
                Operator.NEQ -> equality(context, negated = true)
                Operator.LT -> compare(context) { it < 0 }
                Operator.LTE -> compare(context) { it <= 0 }
                Operator.GT -> compare(context) { it > 0 }
                Operator.GTE -> compare(context) { it >= 0 }
                Operator.PLUS -> arithmetic(context) { leftValue, rightValue -> Math.addExact(leftValue, rightValue) }
                Operator.MINUS -> arithmetic(context) { leftValue, rightValue -> Math.subtractExact(leftValue, rightValue) }
            }
    }

    data class Not(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitNot(this)

        override fun evaluate(context: RowContext): Value {
            val value = operand.evaluate(context).asBoolOrNull("NOT")
            return if (value == null) Value.Null else Value.Bool(!value)
        }
    }

    enum class Operator(
        val symbol: String,
    ) {
        AND("AND"),
        OR("OR"),
        EQ("="),
        NEQ("<>"),
        LT("<"),
        LTE("<="),
        GT(">"),
        GTE(">="),
        PLUS("+"),
        MINUS("-"),
    }

    interface Visitor<R> {
        fun visitLiteral(expression: Literal): R

        fun visitColumn(expression: Column): R

        fun visitFunction(expression: Function): R

        fun visitBinary(expression: Binary): R

        fun visitNot(expression: Not): R
    }

    class Printer : Visitor<String> {
        override fun visitLiteral(expression: Literal): String = expression.value.toString()

        override fun visitColumn(expression: Column): String {
            val prefix = expression.qualifier?.let { "$it." } ?: ""
            return "$prefix${expression.name}"
        }

        override fun visitFunction(expression: Function): String {
            val arguments = if (expression.star) "*" else expression.arguments.joinToString(", ") { it.accept(this) }
            return "${expression.name.uppercase()}($arguments)"
        }

        override fun visitBinary(expression: Binary): String =
            "(${expression.left.accept(this)} ${expression.operator.symbol} ${expression.right.accept(this)})"

        override fun visitNot(expression: Not): String = "NOT ${expression.operand.accept(this)}"
    }
}

private fun Expression.Binary.evaluateAnd(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBoolOrNull(operator.symbol)
    if (leftValue == false) return Value.Bool(false)
    val rightValue = right.evaluate(context).asBoolOrNull(operator.symbol)
    if (rightValue == false) return Value.Bool(false)
    return if (leftValue == true && rightValue == true) Value.Bool(true) else Value.Null
}

private fun Expression.Binary.evaluateOr(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBoolOrNull(operator.symbol)
    if (leftValue == true) return Value.Bool(true)
    val rightValue = right.evaluate(context).asBoolOrNull(operator.symbol)
    if (rightValue == true) return Value.Bool(true)
    return if (leftValue == false && rightValue == false) Value.Bool(false) else Value.Null
}

private fun Expression.Binary.equality(
    context: RowContext,
    negated: Boolean,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    return Value.Bool(leftValue == rightValue != negated)
}

private fun Expression.Binary.compare(
    context: RowContext,
    matches: (Int) -> Boolean,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    val order =
        when {
            leftValue is Value.Int && rightValue is Value.Int -> leftValue.value.compareTo(rightValue.value)
            leftValue is Value.Text && rightValue is Value.Text -> leftValue.value.compareTo(rightValue.value)
            leftValue is Value.Bool && rightValue is Value.Bool -> leftValue.value.compareTo(rightValue.value)
            else -> throw SqlException("Cannot compare $leftValue with $rightValue")
        }
    return Value.Bool(matches(order))
}

private fun Expression.Binary.arithmetic(
    context: RowContext,
    operation: (Int, Int) -> Int,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    if (leftValue !is Value.Int || rightValue !is Value.Int) {
        throw SqlException("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
    }
    val result =
        try {
            operation(leftValue.value, rightValue.value)
        } catch (e: ArithmeticException) {
            throw SqlException("Integer overflow in '${operator.symbol}'", cause = e)
        }
    return Value.Int(result)
}

/** The value of a boolean expression, or null when it is SQL NULL. */
internal fun Value.asBoolOrNull(operator: String): Boolean? =
    when (this) {
        is Value.Bool -> value
        is Value.Null -> null
        else -> throw SqlException("Operator '$operator' requires a boolean, got $this")
    }

/** A predicate position (WHERE, JOIN ON): only TRUE matches; FALSE and NULL do not. */
internal fun Value.asPredicate(operator: String): Boolean = asBoolOrNull(operator) == true
