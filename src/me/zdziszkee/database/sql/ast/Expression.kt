package me.zdziszkee.database.sql.ast

import me.zdziszkee.database.data.Row
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.SqlException

class RowContext(
    val columnNames: List<String>,
    val row: Row,
) {
    fun resolve(name: String): Value {
        val index = columnNames.indexOfFirst { it.equals(name, ignoreCase = true) }
        if (index < 0) throw SqlException("Unknown column: $name")
        return row.values[index]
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
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitColumn(this)

        override fun evaluate(context: RowContext): Value = context.resolve(name)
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
                Operator.EQ -> Value.Bool(left.evaluate(context) == right.evaluate(context))
                Operator.NEQ -> Value.Bool(left.evaluate(context) != right.evaluate(context))
                Operator.LT -> compare(context) { it < 0 }
                Operator.LTE -> compare(context) { it <= 0 }
                Operator.GT -> compare(context) { it > 0 }
                Operator.GTE -> compare(context) { it >= 0 }
                Operator.PLUS -> arithmetic(context) { leftValue, rightValue -> leftValue + rightValue }
                Operator.MINUS -> arithmetic(context) { leftValue, rightValue -> leftValue - rightValue }
            }
    }

    data class Not(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitNot(this)

        override fun evaluate(context: RowContext): Value = Value.Bool(!operand.evaluate(context).asBool("NOT"))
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

        fun visitBinary(expression: Binary): R

        fun visitNot(expression: Not): R
    }

    class Printer : Visitor<String> {
        override fun visitLiteral(expression: Literal): String = expression.value.toString()

        override fun visitColumn(expression: Column): String = expression.name

        override fun visitBinary(expression: Binary): String =
            "(${expression.left.accept(this)} ${expression.operator.symbol} ${expression.right.accept(this)})"

        override fun visitNot(expression: Not): String = "NOT ${expression.operand.accept(this)}"
    }
}

private fun Expression.Binary.evaluateAnd(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBool(operator.symbol)
    return if (leftValue) Value.Bool(right.evaluate(context).asBool(operator.symbol)) else Value.Bool(false)
}

private fun Expression.Binary.evaluateOr(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBool(operator.symbol)
    return if (leftValue) Value.Bool(true) else Value.Bool(right.evaluate(context).asBool(operator.symbol))
}

private fun Expression.Binary.compare(
    context: RowContext,
    matches: (Int) -> Boolean,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    val order =
        when {
            leftValue is Value.Int && rightValue is Value.Int -> leftValue.value.compareTo(rightValue.value)
            leftValue is Value.Text && rightValue is Value.Text -> leftValue.value.compareTo(rightValue.value)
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
    if (leftValue !is Value.Int || rightValue !is Value.Int) {
        throw SqlException("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
    }
    return Value.Int(operation(leftValue.value, rightValue.value))
}

fun Value.asBool(operator: String): Boolean =
    if (this is Value.Bool) value else throw SqlException("Operator '$operator' requires a boolean, got $this")
