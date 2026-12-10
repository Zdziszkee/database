package me.zdziszkee.database.frontend.ast

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.frontend.Type
import me.zdziszkee.database.frontend.compare
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal
import java.math.RoundingMode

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

class Context(
    val columns: List<ColumnRef>,
    val row: Row,
    val outer: Context? = null,
    val runner: Runner? = null,
) {
    fun resolve(
        name: String,
        qualifier: String? = null,
    ): Value {
        val matches = columns.withIndex().filter { (_, column) -> column.matches(qualifier, name) }
        // Unqualified names prefer the projection aliases over source columns of the same name.
        val unqualified = matches.filter { it.value.qualifier == null }
        val candidates = if (qualifier == null && unqualified.isNotEmpty()) unqualified else matches
        if (candidates.isEmpty()) {
            val outerContext = outer
            if (outerContext != null) return outerContext.resolve(name, qualifier)
        }
        val display = if (qualifier == null) name else "$qualifier.$name"
        return when {
            candidates.isEmpty() -> throw Failure("Unknown column: $display")
            candidates.size > 1 -> throw Failure("Ambiguous column: $display")
            else -> row.values[candidates.single().index]
        }
    }
}

fun interface Runner {
    fun execute(
        query: Statement.Query,
        outer: Context?,
    ): List<Row>
}

sealed interface Expression {
    fun <R> accept(visitor: Visitor<R>): R

    fun evaluate(context: Context): Value

    data class Literal(
        val value: Value,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitLiteral(this)

        override fun evaluate(context: Context): Value = value
    }

    data class Column(
        val name: String,
        val qualifier: String? = null,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitColumn(this)

        override fun evaluate(context: Context): Value = context.resolve(name, qualifier)
    }

    /** An aggregate call such as COUNT(*) or SUM(x); evaluated by the grouping executor. */
    data class Function(
        val name: String,
        val arguments: List<Expression>,
        val star: Boolean = false,
        val distinct: Boolean = false,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitFunction(this)

        override fun evaluate(context: Context): Value =
            throw Failure("Aggregate function '${name.uppercase()}' is only allowed in a grouped SELECT")
    }

    data class Binary(
        val left: Expression,
        val operator: Operator,
        val right: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitBinary(this)

        override fun evaluate(context: Context): Value =
            when (operator) {
                Operator.AND -> evaluateAnd(context)
                Operator.OR -> evaluateOr(context)
                Operator.EQ -> evaluateComparison(context)
                Operator.NEQ -> evaluateComparison(context)
                Operator.LT -> evaluateComparison(context)
                Operator.LTE -> evaluateComparison(context)
                Operator.GT -> evaluateComparison(context)
                Operator.GTE -> evaluateComparison(context)
                Operator.PLUS -> evaluateArithmetic(context)
                Operator.MINUS -> evaluateArithmetic(context)
                Operator.MULTIPLY -> evaluateArithmetic(context)
                Operator.DIVIDE -> evaluateArithmetic(context)
                Operator.CONCAT -> evaluateConcat(context)
            }
    }

    data class Not(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitNot(this)

        override fun evaluate(context: Context): Value {
            val value = operand.evaluate(context).asBoolOrNull("NOT")
            return if (value == null) Value.Null else Value.Bool(!value)
        }
    }

    data class Minus(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitMinus(this)

        override fun evaluate(context: Context): Value = evaluateMinus(context)
    }

    data class IsNull(
        val operand: Expression,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitIsNull(this)

        override fun evaluate(context: Context): Value {
            val value = operand.evaluate(context)
            return Value.Bool(value is Value.Null != negated)
        }
    }

    data class In(
        val operand: Expression,
        val elements: List<Expression>,
        val subquery: Statement.Query?,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitIn(this)

        override fun evaluate(context: Context): Value = evaluateIn(context)
    }

    data class Between(
        val operand: Expression,
        val low: Expression,
        val high: Expression,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitBetween(this)

        override fun evaluate(context: Context): Value = evaluateBetween(context)
    }

    data class Like(
        val operand: Expression,
        val pattern: Expression,
        val escape: Expression?,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitLike(this)

        override fun evaluate(context: Context): Value = evaluateLike(context)
    }

    data class Exists(
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitExists(this)

        override fun evaluate(context: Context): Value {
            val rows = context.requireSubqueryRunner().execute(query, context)
            return Value.Bool(rows.isNotEmpty())
        }
    }

    data class Subquery(
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitSubquery(this)

        override fun evaluate(context: Context): Value = evaluateScalarSubquery(context)
    }

    data class Quantified(
        val left: Expression,
        val operator: Operator,
        val quantifier: Quantifier,
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitQuantified(this)

        override fun evaluate(context: Context): Value = evaluateQuantified(context)
    }

    data class Case(
        val operand: Expression?,
        val whens: List<CaseWhen>,
        val elseResult: Expression?,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitCase(this)

        override fun evaluate(context: Context): Value = evaluateCase(context)
    }

    data class CaseWhen(
        val condition: Expression,
        val result: Expression,
    )

    data class Cast(
        val operand: Expression,
        val target: Type,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitCast(this)

        override fun evaluate(context: Context): Value = castValue(operand.evaluate(context), target)
    }

    data class ScalarFunction(
        val name: String,
        val arguments: List<Expression>,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitScalarFunction(this)

        override fun evaluate(context: Context): Value = evaluateScalarFunction(context)
    }

    data object DefaultValue : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitDefaultValue(this)

        override fun evaluate(context: Context): Value = throw Failure("DEFAULT is only allowed in INSERT or UPDATE")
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
        MULTIPLY("*"),
        DIVIDE("/"),
        CONCAT("||"),
    }

    enum class Quantifier {
        ANY,
        ALL,
    }

    interface OperandVisitor<R> {
        fun visitLiteral(expression: Literal): R

        fun visitColumn(expression: Column): R

        fun visitFunction(expression: Function): R

        fun visitNot(expression: Not): R

        fun visitMinus(expression: Minus): R

        fun visitIsNull(expression: IsNull): R

        fun visitScalarFunction(expression: ScalarFunction): R

        fun visitDefaultValue(expression: DefaultValue): R
    }

    interface BinaryVisitor<R> {
        fun visitBinary(expression: Binary): R

        fun visitIn(expression: In): R

        fun visitBetween(expression: Between): R

        fun visitLike(expression: Like): R

        fun visitCase(expression: Case): R

        fun visitCast(expression: Cast): R
    }

    interface QueryVisitor<R> {
        fun visitExists(expression: Exists): R

        fun visitSubquery(expression: Subquery): R

        fun visitQuantified(expression: Quantified): R
    }

    interface Visitor<R> :
        OperandVisitor<R>,
        BinaryVisitor<R>,
        QueryVisitor<R>

    class Printer : Visitor<String> {
        override fun visitLiteral(expression: Literal): String = expression.value.toString()

        override fun visitColumn(expression: Column): String {
            val prefix = expression.qualifier?.let { "$it." } ?: ""
            return "$prefix${expression.name}"
        }

        override fun visitFunction(expression: Function): String {
            val arguments =
                when {
                    expression.star -> {
                        "*"
                    }

                    expression.distinct -> {
                        val rendered = expression.arguments.joinToString(", ") { it.accept(this) }
                        "DISTINCT $rendered"
                    }

                    else -> {
                        expression.arguments.joinToString(", ") { it.accept(this) }
                    }
                }
            return "${expression.name.uppercase()}($arguments)"
        }

        override fun visitBinary(expression: Binary): String =
            "(${expression.left.accept(this)} ${expression.operator.symbol} ${expression.right.accept(this)})"

        override fun visitNot(expression: Not): String = "NOT ${expression.operand.accept(this)}"

        override fun visitMinus(expression: Minus): String = "(-${expression.operand.accept(this)})"

        override fun visitIsNull(expression: IsNull): String {
            val negated = if (expression.negated) "NOT " else ""
            return "(${expression.operand.accept(this)} IS ${negated}NULL)"
        }

        override fun visitIn(expression: In): String {
            val negated = if (expression.negated) "NOT " else ""
            val operand = expression.operand.accept(this)
            val subquery = expression.subquery
            return if (subquery != null) {
                "($operand ${negated}IN (${subquery.toSql()}))"
            } else {
                val elements = expression.elements.joinToString(", ") { it.accept(this) }
                "($operand ${negated}IN ($elements))"
            }
        }

        override fun visitBetween(expression: Between): String {
            val negated = if (expression.negated) "NOT " else ""
            val operand = expression.operand.accept(this)
            val low = expression.low.accept(this)
            val high = expression.high.accept(this)
            return "($operand ${negated}BETWEEN $low AND $high)"
        }

        override fun visitLike(expression: Like): String {
            val negated = if (expression.negated) "NOT " else ""
            val operand = expression.operand.accept(this)
            val pattern = expression.pattern.accept(this)
            val escape = expression.escape
            val suffix = if (escape == null) "" else " ESCAPE ${escape.accept(this)}"
            return "($operand ${negated}LIKE $pattern$suffix)"
        }

        override fun visitExists(expression: Exists): String = "EXISTS (${expression.query.toSql()})"

        override fun visitSubquery(expression: Subquery): String = "(${expression.query.toSql()})"

        override fun visitQuantified(expression: Quantified): String {
            val left = expression.left.accept(this)
            return "($left ${expression.operator.symbol} ${expression.quantifier.name} (${expression.query.toSql()}))"
        }

        override fun visitCase(expression: Case): String =
            buildString {
                append("CASE")
                expression.operand?.let {
                    append(" ")
                    append(it.accept(this@Printer))
                }
                expression.whens.forEach { whenClause ->
                    append(" WHEN ")
                    append(whenClause.condition.accept(this@Printer))
                    append(" THEN ")
                    append(whenClause.result.accept(this@Printer))
                }
                expression.elseResult?.let {
                    append(" ELSE ")
                    append(it.accept(this@Printer))
                }
                append(" END")
            }

        override fun visitCast(expression: Cast): String = "CAST(${expression.operand.accept(this)} AS ${expression.target})"

        override fun visitScalarFunction(expression: ScalarFunction): String {
            val arguments = expression.arguments.joinToString(", ") { it.accept(this) }
            return "${expression.name.uppercase()}($arguments)"
        }

        override fun visitDefaultValue(expression: DefaultValue): String = "DEFAULT"
    }
}

private const val SUBSTRING = "SUBSTRING"
private const val POSITION = "POSITION"
private const val TRIM_BOTH = "TRIM_BOTH"
private const val TRIM_LEADING = "TRIM_LEADING"
private const val TRIM_TRAILING = "TRIM_TRAILING"

private val SCALAR_FUNCTIONS =
    setOf("UPPER", "LOWER", "LENGTH", "CHAR_LENGTH", "ABS", "COALESCE", "NULLIF", SUBSTRING, POSITION)
private val TRIM_FUNCTIONS = setOf(TRIM_BOTH, TRIM_LEADING, TRIM_TRAILING)

private fun Expression.Binary.evaluateAnd(context: Context): Value {
    val leftValue = left.evaluate(context).asBoolOrNull(operator.symbol)
    if (leftValue == false) return Value.Bool(false)
    val rightValue = right.evaluate(context).asBoolOrNull(operator.symbol)
    if (rightValue == false) return Value.Bool(false)
    return if (leftValue == true && rightValue == true) Value.Bool(true) else Value.Null
}

private fun Expression.Binary.evaluateOr(context: Context): Value {
    val leftValue = left.evaluate(context).asBoolOrNull(operator.symbol)
    if (leftValue == true) return Value.Bool(true)
    val rightValue = right.evaluate(context).asBoolOrNull(operator.symbol)
    if (rightValue == true) return Value.Bool(true)
    return if (leftValue == false && rightValue == false) Value.Bool(false) else Value.Null
}

private fun Expression.Binary.evaluateComparison(context: Context): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    val result = compareNullable(leftValue, rightValue, operator)
    return if (result == null) Value.Null else Value.Bool(result)
}

private fun compareNullable(
    left: Value,
    right: Value,
    operator: Expression.Operator,
): Boolean? {
    if (left is Value.Null || right is Value.Null) return null
    return comparisonMatches(compare(left, right), operator)
}

private fun comparisonMatches(
    comparison: Int,
    operator: Expression.Operator,
): Boolean =
    when (operator) {
        Expression.Operator.EQ -> comparison == 0
        Expression.Operator.NEQ -> comparison != 0
        Expression.Operator.LT -> comparison < 0
        Expression.Operator.LTE -> comparison <= 0
        Expression.Operator.GT -> comparison > 0
        Expression.Operator.GTE -> comparison >= 0
        else -> error("Operator '${operator.symbol}' is not a comparison")
    }

private fun Expression.Binary.evaluateArithmetic(context: Context): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    return when {
        leftValue is Value.Int && rightValue is Value.Int -> intArithmetic(leftValue.value, rightValue.value)
        isNumeric(leftValue) && isNumeric(rightValue) -> decimalArithmetic(leftValue, rightValue)
        else -> throw Failure("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
    }
}

private fun isNumeric(value: Value): Boolean = value is Value.Int || value is Value.Decimal

private fun fail(
    message: String,
    cause: Throwable? = null,
): Nothing = throw Failure(message, cause = cause)

private fun Expression.Binary.intArithmetic(
    leftValue: Int,
    rightValue: Int,
): Value {
    if (operator == Expression.Operator.DIVIDE && rightValue == 0) {
        fail("Division by zero")
    }
    if (operator == Expression.Operator.DIVIDE && leftValue == Int.MIN_VALUE && rightValue == -1) {
        fail("Integer overflow in '${operator.symbol}'")
    }
    val result =
        try {
            when (operator) {
                Expression.Operator.PLUS -> Math.addExact(leftValue, rightValue)
                Expression.Operator.MINUS -> Math.subtractExact(leftValue, rightValue)
                Expression.Operator.MULTIPLY -> Math.multiplyExact(leftValue, rightValue)
                Expression.Operator.DIVIDE -> leftValue / rightValue
                else -> error("Operator '${operator.symbol}' is not arithmetic")
            }
        } catch (e: ArithmeticException) {
            fail("Integer overflow in '${operator.symbol}'", e)
        }
    return Value.Int(result)
}

private fun Expression.Binary.decimalArithmetic(
    leftValue: Value,
    rightValue: Value,
): Value {
    val leftDecimal = toDecimal(leftValue)
    val rightDecimal = toDecimal(rightValue)
    if (operator == Expression.Operator.DIVIDE && rightDecimal.compareTo(BigDecimal.ZERO) == 0) {
        throw Failure("Division by zero")
    }
    val result =
        when (operator) {
            Expression.Operator.PLUS -> leftDecimal.add(rightDecimal)
            Expression.Operator.MINUS -> leftDecimal.subtract(rightDecimal)
            Expression.Operator.MULTIPLY -> leftDecimal.multiply(rightDecimal)
            Expression.Operator.DIVIDE -> leftDecimal.divide(rightDecimal, 10, RoundingMode.HALF_UP)
            else -> error("Operator '${operator.symbol}' is not arithmetic")
        }
    return Value.Decimal(result)
}

private fun toDecimal(value: Value): BigDecimal =
    when (value) {
        is Value.Int -> BigDecimal.valueOf(value.value.toLong())
        is Value.Decimal -> value.value
        else -> error("Value $value is not numeric")
    }

private fun Expression.Binary.evaluateConcat(context: Context): Value {
    val leftValue = left.evaluate(context)
    val rightValue = right.evaluate(context)
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    if (leftValue is Value.Text && rightValue is Value.Text) {
        return Value.Text(leftValue.value + rightValue.value)
    }
    throw Failure("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
}

private fun Expression.Minus.evaluateMinus(context: Context): Value {
    val value = operand.evaluate(context)
    return when (value) {
        is Value.Null -> {
            Value.Null
        }

        is Value.Int -> {
            val result =
                try {
                    Math.negateExact(value.value)
                } catch (e: ArithmeticException) {
                    throw Failure("Integer overflow in '-'", cause = e)
                }
            Value.Int(result)
        }

        is Value.Decimal -> {
            Value.Decimal(value.value.negate())
        }

        else -> {
            throw Failure("Cannot apply '-' to $value")
        }
    }
}

private fun Context.requireSubqueryRunner(): Runner = runner ?: throw Failure("Subquery is not supported in this context")

private fun singleColumnValues(rows: List<Row>): List<Value> =
    rows.map { row ->
        if (row.values.size != 1) {
            throw Failure("Subquery must return exactly one column")
        }
        row.values.single()
    }

private fun Expression.In.evaluateIn(context: Context): Value {
    val operandValue = operand.evaluate(context)
    val subqueryValue = subquery
    val candidates =
        if (subqueryValue != null) {
            val rows = context.requireSubqueryRunner().execute(subqueryValue, context)
            singleColumnValues(rows)
        } else {
            elements.map { it.evaluate(context) }
        }
    var sawNull = false
    var matched = false
    for (candidate in candidates) {
        if (operandValue is Value.Null || candidate is Value.Null) {
            sawNull = true
        } else if (compare(operandValue, candidate) == 0) {
            matched = true
            break
        }
    }
    return when {
        matched -> Value.Bool(!negated)
        sawNull -> Value.Null
        else -> Value.Bool(negated)
    }
}

private fun Expression.Between.evaluateBetween(context: Context): Value {
    val operandValue = operand.evaluate(context)
    val lowValue = low.evaluate(context)
    val highValue = high.evaluate(context)
    val lower = compareNullable(operandValue, lowValue, Expression.Operator.GTE)
    val upper = compareNullable(operandValue, highValue, Expression.Operator.LTE)
    val result: Boolean? =
        when {
            lower == false || upper == false -> false
            lower == null || upper == null -> null
            else -> true
        }
    return if (result == null) Value.Null else Value.Bool(if (negated) !result else result)
}

private fun Expression.Like.evaluateLike(context: Context): Value {
    val operandValue = operand.evaluate(context)
    val patternValue = pattern.evaluate(context)
    val escapeValue = escape?.evaluate(context)
    if (operandValue is Value.Null || patternValue is Value.Null) return Value.Null
    if (escapeValue is Value.Null) return Value.Null
    if (operandValue !is Value.Text) {
        throw Failure("LIKE requires TEXT values, got $operandValue")
    }
    if (patternValue !is Value.Text) {
        throw Failure("LIKE requires TEXT values, got $patternValue")
    }
    val escapeChar = likeEscapeChar(escapeValue)
    val matched = likePatternToRegex(patternValue.value, escapeChar).matches(operandValue.value)
    return Value.Bool(if (negated) !matched else matched)
}

private fun likeEscapeChar(escapeValue: Value?): Char =
    when (escapeValue) {
        null -> {
            '\\'
        }

        is Value.Text -> {
            if (escapeValue.value.length != 1) {
                throw Failure("LIKE ESCAPE must be a single character")
            }
            escapeValue.value[0]
        }

        else -> {
            throw Failure("LIKE ESCAPE must be a single character")
        }
    }

private fun likePatternToRegex(
    pattern: String,
    escape: Char,
): Regex {
    val builder = StringBuilder()
    var index = 0
    while (index < pattern.length) {
        val symbol = pattern[index]
        when {
            symbol == escape -> {
                if (index + 1 >= pattern.length) {
                    throw Failure("LIKE pattern must not end with escape character")
                }
                builder.append(Regex.escape(pattern[index + 1].toString()))
                index++
            }

            symbol == '%' -> {
                builder.append(".*")
            }

            symbol == '_' -> {
                builder.append(".")
            }

            else -> {
                builder.append(Regex.escape(symbol.toString()))
            }
        }
        index++
    }
    return Regex(builder.toString(), setOf(RegexOption.DOT_MATCHES_ALL))
}

private fun Expression.Subquery.evaluateScalarSubquery(context: Context): Value {
    val rows = context.requireSubqueryRunner().execute(query, context)
    if (rows.isEmpty()) return Value.Null
    if (rows.size > 1) {
        throw Failure("Scalar subquery returned more than one row")
    }
    val values = rows.single().values
    if (values.size != 1) {
        throw Failure("Scalar subquery must return exactly one column")
    }
    return values.single()
}

private fun Expression.Quantified.evaluateQuantified(context: Context): Value {
    val leftValue = left.evaluate(context)
    val rows = context.requireSubqueryRunner().execute(query, context)
    val values = singleColumnValues(rows)
    var sawNull = false
    var sawTrue = false
    var sawFalse = false
    for (value in values) {
        when (compareNullable(leftValue, value, operator)) {
            true -> sawTrue = true
            false -> sawFalse = true
            null -> sawNull = true
        }
    }
    val result: Boolean? =
        when (quantifier) {
            Expression.Quantifier.ANY -> {
                when {
                    sawTrue -> true
                    sawNull -> null
                    else -> false
                }
            }

            Expression.Quantifier.ALL -> {
                when {
                    sawFalse -> false
                    sawNull -> null
                    else -> true
                }
            }
        }
    return if (result == null) Value.Null else Value.Bool(result)
}

private fun Expression.Case.evaluateCase(context: Context): Value {
    val operandValue = operand?.evaluate(context)
    for (whenClause in whens) {
        val matched =
            if (operandValue != null) {
                val conditionValue = whenClause.condition.evaluate(context)
                isEqualTrue(operandValue, conditionValue)
            } else {
                whenClause.condition.evaluate(context).asBoolOrNull("CASE") == true
            }
        if (matched) return whenClause.result.evaluate(context)
    }
    return elseResult?.evaluate(context) ?: Value.Null
}

private fun isEqualTrue(
    left: Value,
    right: Value,
): Boolean {
    if (left is Value.Null || right is Value.Null) return false
    return compare(left, right) == 0
}

internal fun castValue(
    value: Value,
    target: Type,
): Value {
    if (value is Value.Null) return Value.Null
    return when (target) {
        is Type.INT -> castToInt(value)
        is Type.DECIMAL -> castToDecimal(value, target)
        is Type.BOOL -> castToBool(value)
        is Type.DATE -> castToDate(value)
        is Type.TIME -> castToTime(value)
        is Type.TIMESTAMP -> castToTimestamp(value)
        is Type.TEXT, is Type.VARCHAR, is Type.CHAR -> Value.Text(valueToText(value))
    }
}

private fun valueToText(value: Value): String =
    when (value) {
        is Value.Text -> value.value
        is Value.Int -> value.value.toString()
        is Value.Decimal -> value.value.toPlainString()
        is Value.Bool -> value.value.toString()
        is Value.Date -> value.value.toString()
        is Value.Time -> value.value.toString()
        is Value.Timestamp -> value.value.toString().replace('T', ' ')
        is Value.Null -> "NULL"
    }

private fun castToInt(value: Value): Value =
    when (value) {
        is Value.Int -> value
        is Value.Decimal -> decimalToInt(value)
        is Value.Text -> textToInt(value)
        else -> cannotCastInt(value)
    }

private fun decimalToInt(value: Value.Decimal): Value {
    val result =
        try {
            value.value.toBigIntegerExact().intValueExact()
        } catch (e: ArithmeticException) {
            cannotCastInt(value, cause = e)
        }
    return Value.Int(result)
}

private fun textToInt(value: Value.Text): Value {
    val parsed = value.value.trim().toIntOrNull() ?: cannotCastInt(value)
    return Value.Int(parsed)
}

private fun cannotCastInt(
    value: Value,
    cause: Throwable? = null,
): Nothing = throw Failure("Cannot cast $value to INT", cause = cause)

private fun cannotCastDecimal(
    value: Value,
    target: Type.DECIMAL? = null,
    cause: Throwable? = null,
): Nothing {
    val destination = target?.toString() ?: "DECIMAL"
    throw Failure("Cannot cast $value to $destination", cause = cause)
}

private fun castToDecimal(
    value: Value,
    target: Type.DECIMAL,
): Value {
    val raw =
        when (value) {
            is Value.Int -> BigDecimal.valueOf(value.value.toLong())
            is Value.Decimal -> value.value
            is Value.Text -> textToDecimal(value)
            else -> cannotCastDecimal(value, target)
        }
    val scaled = raw.setScale(target.scale, RoundingMode.HALF_UP)
    if (scaled.precision() - scaled.scale() > target.precision - target.scale) {
        cannotCastDecimal(value, target)
    }
    return Value.Decimal(scaled)
}

private fun textToDecimal(value: Value.Text): BigDecimal {
    val parsed =
        try {
            BigDecimal(value.value.trim())
        } catch (e: NumberFormatException) {
            cannotCastDecimal(value, cause = e)
        }
    return parsed
}

private fun castToBool(value: Value): Value =
    when (value) {
        is Value.Bool -> value
        is Value.Text -> textToBool(value)
        else -> throw Failure("Cannot cast $value to BOOL")
    }

private fun textToBool(value: Value.Text): Value =
    when (value.value.trim().uppercase()) {
        "TRUE" -> Value.Bool(true)
        "FALSE" -> Value.Bool(false)
        else -> throw Failure("Cannot cast $value to BOOL")
    }

private fun castToDate(value: Value): Value =
    when (value) {
        is Value.Date -> value
        is Value.Timestamp -> Value.Date(value.value.date)
        is Value.Text -> textToDate(value)
        else -> throw Failure("Cannot cast $value to DATE")
    }

private fun textToDate(value: Value.Text): Value {
    val parsed =
        try {
            LocalDate.parse(value.value.trim())
        } catch (e: IllegalArgumentException) {
            throw Failure("Cannot cast $value to DATE", cause = e)
        }
    return Value.Date(parsed)
}

private fun castToTime(value: Value): Value =
    when (value) {
        is Value.Time -> value
        is Value.Timestamp -> Value.Time(value.value.time)
        is Value.Text -> textToTime(value)
        else -> throw Failure("Cannot cast $value to TIME")
    }

private fun textToTime(value: Value.Text): Value {
    val parsed =
        try {
            LocalTime.parse(value.value.trim())
        } catch (e: IllegalArgumentException) {
            throw Failure("Cannot cast $value to TIME", cause = e)
        }
    return Value.Time(parsed)
}

private fun castToTimestamp(value: Value): Value =
    when (value) {
        is Value.Timestamp -> value
        is Value.Date -> Value.Timestamp(value.value.atTime(0, 0))
        is Value.Text -> textToTimestamp(value)
        else -> throw Failure("Cannot cast $value to TIMESTAMP")
    }

private fun textToTimestamp(value: Value.Text): Value {
    val text = value.value.trim()
    val normalized = if (text.contains(' ') && !text.contains('T')) text.replaceFirst(' ', 'T') else text
    val parsed =
        try {
            LocalDateTime.parse(normalized)
        } catch (e: IllegalArgumentException) {
            throw Failure("Cannot cast $value to TIMESTAMP", cause = e)
        }
    return Value.Timestamp(parsed)
}

private fun Expression.ScalarFunction.evaluateScalarFunction(context: Context): Value {
    val functionName = name.uppercase()
    if (functionName !in SCALAR_FUNCTIONS && functionName !in TRIM_FUNCTIONS) {
        throw Failure("Unknown function: $functionName")
    }
    return when (functionName) {
        "COALESCE" -> evaluateCoalesce(context)
        "NULLIF" -> evaluateNullif(context)
        else -> evaluateStrictScalar(functionName, context)
    }
}

private fun Expression.ScalarFunction.evaluateCoalesce(context: Context): Value {
    if (arguments.isEmpty()) {
        throw Failure("COALESCE expects at least one argument")
    }
    for (argument in arguments) {
        val value = argument.evaluate(context)
        if (value !is Value.Null) return value
    }
    return Value.Null
}

private fun Expression.ScalarFunction.evaluateNullif(context: Context): Value {
    if (arguments.size != 2) {
        throw Failure("NULLIF expects two arguments")
    }
    val leftValue = arguments[0].evaluate(context)
    val rightValue = arguments[1].evaluate(context)
    if (leftValue is Value.Null) return Value.Null
    if (rightValue is Value.Null) return leftValue
    return if (compare(leftValue, rightValue) == 0) Value.Null else leftValue
}

private fun Expression.ScalarFunction.evaluateStrictScalar(
    functionName: String,
    context: Context,
): Value {
    requireScalarArity(functionName, arguments.size)
    val values = arguments.map { it.evaluate(context) }
    if (values.any { it is Value.Null }) return Value.Null
    return when (functionName) {
        "UPPER" -> Value.Text(values[0].requireText(functionName).uppercase())
        "LOWER" -> Value.Text(values[0].requireText(functionName).lowercase())
        "LENGTH", "CHAR_LENGTH" -> Value.Int(values[0].requireText(functionName).length)
        "ABS" -> absValue(values[0])
        SUBSTRING -> substringValue(values)
        POSITION -> positionValue(values)
        TRIM_BOTH, TRIM_LEADING, TRIM_TRAILING -> trimValue(functionName, values)
        else -> throw Failure("Unknown function: $functionName")
    }
}

private fun requireScalarArity(
    functionName: String,
    count: Int,
) {
    val errorMessage: String? =
        when (functionName) {
            SUBSTRING -> {
                if (count == 2 || count == 3) null else "SUBSTRING expects two or three arguments"
            }

            POSITION, TRIM_BOTH, TRIM_LEADING, TRIM_TRAILING -> {
                if (count == 2) null else "$functionName expects two arguments"
            }

            else -> {
                if (count == 1) null else "$functionName expects one argument"
            }
        }
    if (errorMessage != null) throw Failure(errorMessage)
}

private fun Value.requireText(functionName: String): String =
    if (this is Value.Text) {
        value
    } else {
        throw Failure("$functionName requires TEXT values, got $this")
    }

private fun Value.requireInt(functionName: String): Int =
    if (this is Value.Int) {
        value
    } else {
        throw Failure("$functionName requires INT values, got $this")
    }

private fun absValue(value: Value): Value =
    when (value) {
        is Value.Int -> {
            val result =
                try {
                    Math.absExact(value.value)
                } catch (e: ArithmeticException) {
                    throw Failure("Integer overflow in 'ABS'", cause = e)
                }
            Value.Int(result)
        }

        is Value.Decimal -> {
            Value.Decimal(value.value.abs())
        }

        else -> {
            throw Failure("ABS requires INT or DECIMAL values, got $value")
        }
    }

private fun substringValue(values: List<Value>): Value {
    val text = values[0].requireText(SUBSTRING)
    val start = values[1].requireInt(SUBSTRING)
    if (start < 1) {
        throw Failure("SUBSTRING start must be positive")
    }
    val from = start - 1
    if (from >= text.length) return Value.Text("")
    val remaining = text.length - from
    val lengthArgument = if (values.size > 2) values[2].requireInt(SUBSTRING) else null
    if (lengthArgument != null && lengthArgument < 0) {
        throw Failure("SUBSTRING length must not be negative")
    }
    val take = if (lengthArgument == null) remaining else minOf(lengthArgument, remaining)
    return Value.Text(text.substring(from, from + take))
}

private fun positionValue(values: List<Value>): Value {
    val substring = values[0].requireText(POSITION)
    val text = values[1].requireText(POSITION)
    val index = text.indexOf(substring)
    return Value.Int(if (index < 0) 0 else index + 1)
}

private fun trimValue(
    functionName: String,
    values: List<Value>,
): Value {
    val chars = values[0].requireText(functionName)
    val text = values[1].requireText(functionName)
    val result =
        when (functionName) {
            TRIM_LEADING -> text.trimStart { chars.contains(it) }
            TRIM_TRAILING -> text.trimEnd { chars.contains(it) }
            else -> text.trim { chars.contains(it) }
        }
    return Value.Text(result)
}

/** The value of a boolean expression, or null when it is SQL NULL. */
internal fun Value.asBoolOrNull(operator: String): Boolean? =
    when (this) {
        is Value.Bool -> value
        is Value.Null -> null
        else -> throw Failure("Operator '$operator' requires a boolean, got $this")
    }

/** A predicate position (WHERE, JOIN ON): only TRUE matches; FALSE and NULL do not. */
internal fun Value.asPredicate(operator: String): Boolean = asBoolOrNull(operator) == true
