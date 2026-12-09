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
    val isLogical: Boolean = false,
) {
    AND("AND", true),
    OR("OR", true),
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

    override fun evaluate(context: RowContext): Value {
        if (operator.isLogical) return evaluateLogical(context)
        val leftValue = left.evaluate(context)
        val rightValue = right.evaluate(context)
        return when (operator) {
            BinaryOperator.EQ -> {
                Value.BoolValue(leftValue == rightValue)
            }

            BinaryOperator.NEQ -> {
                Value.BoolValue(leftValue != rightValue)
            }

            BinaryOperator.LT, BinaryOperator.LTE, BinaryOperator.GT, BinaryOperator.GTE -> {
                compare(leftValue, rightValue)
            }

            BinaryOperator.PLUS, BinaryOperator.MINUS -> {
                arithmetic(leftValue, rightValue)
            }

            else -> {
                throw SqlException("Unsupported operator: ${operator.symbol}")
            }
        }
    }
}

private fun BinaryExpression.evaluateLogical(context: RowContext): Value {
    val leftValue = left.evaluate(context).asBool(operator.symbol)
    return when (operator) {
        BinaryOperator.AND -> {
            if (!leftValue) Value.BoolValue(false) else Value.BoolValue(right.evaluate(context).asBool(operator.symbol))
        }

        BinaryOperator.OR -> {
            if (leftValue) Value.BoolValue(true) else Value.BoolValue(right.evaluate(context).asBool(operator.symbol))
        }

        else -> {
            throw SqlException("Unsupported operator: ${operator.symbol}")
        }
    }
}

private fun BinaryExpression.compare(
    leftValue: Value,
    rightValue: Value,
): Value {
    val order =
        when {
            leftValue is Value.IntValue && rightValue is Value.IntValue -> {
                leftValue.value.compareTo(rightValue.value)
            }

            leftValue is Value.TextValue && rightValue is Value.TextValue -> {
                leftValue.value.compareTo(rightValue.value)
            }

            else -> {
                throw SqlException("Cannot compare $leftValue with $rightValue")
            }
        }
    val result =
        when (operator) {
            BinaryOperator.LT -> order < 0
            BinaryOperator.LTE -> order <= 0
            BinaryOperator.GT -> order > 0
            BinaryOperator.GTE -> order >= 0
            else -> throw SqlException("Unsupported comparison: ${operator.symbol}")
        }
    return Value.BoolValue(result)
}

private fun BinaryExpression.arithmetic(
    leftValue: Value,
    rightValue: Value,
): Value {
    if (leftValue !is Value.IntValue || rightValue !is Value.IntValue) {
        throw SqlException("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
    }
    val result =
        when (operator) {
            BinaryOperator.PLUS -> leftValue.value + rightValue.value
            BinaryOperator.MINUS -> leftValue.value - rightValue.value
            else -> throw SqlException("Unsupported arithmetic: ${operator.symbol}")
        }
    return Value.IntValue(result)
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
