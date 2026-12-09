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
    fun <R> accept(visitor: ExpressionVisitor<R>): R

    fun evaluate(context: RowContext): Value
}

data class LiteralExpression(
    val value: Value,
) : Expression {
    override fun <R> accept(visitor: ExpressionVisitor<R>): R = visitor.visitLiteral(this)

    override fun evaluate(context: RowContext): Value = value
}

data class ColumnExpression(
    val name: String,
) : Expression {
    override fun <R> accept(visitor: ExpressionVisitor<R>): R = visitor.visitColumn(this)

    override fun evaluate(context: RowContext): Value = context.resolve(name)
}

enum class BinaryOperator(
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

data class BinaryExpression(
    val left: Expression,
    val operator: BinaryOperator,
    val right: Expression,
) : Expression {
    override fun <R> accept(visitor: ExpressionVisitor<R>): R = visitor.visitBinary(this)

    override fun evaluate(context: RowContext): Value =
        when (operator) {
            BinaryOperator.AND -> evaluateAnd(context)
            BinaryOperator.OR -> evaluateOr(context)
            BinaryOperator.EQ -> Value.BoolValue(left.evaluate(context) == right.evaluate(context))
            BinaryOperator.NEQ -> Value.BoolValue(left.evaluate(context) != right.evaluate(context))
            BinaryOperator.LT -> compare(context) { it < 0 }
            BinaryOperator.LTE -> compare(context) { it <= 0 }
            BinaryOperator.GT -> compare(context) { it > 0 }
            BinaryOperator.GTE -> compare(context) { it >= 0 }
            BinaryOperator.PLUS -> arithmetic(context) { leftValue, rightValue -> leftValue + rightValue }
            BinaryOperator.MINUS -> arithmetic(context) { leftValue, rightValue -> leftValue - rightValue }
        }
}

private fun BinaryExpression.evaluateAnd(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBool(operator.symbol)
    return if (leftValue) Value.BoolValue(right.evaluate(context).asBool(operator.symbol)) else Value.BoolValue(false)
}

private fun BinaryExpression.evaluateOr(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBool(operator.symbol)
    return if (leftValue) Value.BoolValue(true) else Value.BoolValue(right.evaluate(context).asBool(operator.symbol))
}

private fun BinaryExpression.compare(
    context: RowContext,
    matches: (Int) -> Boolean,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    val order =
        when {
            leftValue is Value.IntValue && rightValue is Value.IntValue -> leftValue.value.compareTo(rightValue.value)
            leftValue is Value.TextValue && rightValue is Value.TextValue -> leftValue.value.compareTo(rightValue.value)
            else -> throw SqlException("Cannot compare $leftValue with $rightValue")
        }
    return Value.BoolValue(matches(order))
}

private fun BinaryExpression.arithmetic(
    context: RowContext,
    operation: (Int, Int) -> Int,
): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue !is Value.IntValue || rightValue !is Value.IntValue) {
        throw SqlException("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
    }
    return Value.IntValue(operation(leftValue.value, rightValue.value))
}

data class NotExpression(
    val operand: Expression,
) : Expression {
    override fun <R> accept(visitor: ExpressionVisitor<R>): R = visitor.visitNot(this)

    override fun evaluate(context: RowContext): Value = Value.BoolValue(!operand.evaluate(context).asBool("NOT"))
}

fun Value.asBool(operator: String): Boolean =
    if (this is Value.BoolValue) value else throw SqlException("Operator '$operator' requires a boolean, got $this")

interface ExpressionVisitor<R> {
    fun visitLiteral(expression: LiteralExpression): R

    fun visitColumn(expression: ColumnExpression): R

    fun visitBinary(expression: BinaryExpression): R

    fun visitNot(expression: NotExpression): R
}

class PrintExpressionVisitor : ExpressionVisitor<String> {
    override fun visitLiteral(expression: LiteralExpression): String = expression.value.toString()

    override fun visitColumn(expression: ColumnExpression): String = expression.name

    override fun visitBinary(expression: BinaryExpression): String =
        "(${expression.left.accept(this)} ${expression.operator.symbol} ${expression.right.accept(this)})"

    override fun visitNot(expression: NotExpression): String = "NOT ${expression.operand.accept(this)}"
}
