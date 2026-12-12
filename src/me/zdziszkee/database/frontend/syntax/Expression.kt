package me.zdziszkee.database.frontend.syntax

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

data class ColumnReference(
    val name: String,
    val qualifier: String? = null,
)

private fun ColumnReference.matches(
    qualifier: String?,
    name: String,
): Boolean {
    val [referenceName, referenceQualifier] = this
    return referenceName.equals(name, ignoreCase = true) &&
        (qualifier == null || referenceQualifier.equals(qualifier, ignoreCase = true))
}

class Context(
    val columns: List<ColumnReference>,
    val row: Row,
    val outer: Context? = null,
    val runner: Runner? = null,
) {
    fun resolve(
        name: String,
        qualifier: String? = null,
    ): Value {
        val matches = columns.withIndex().filter { [_, column] -> column.matches(qualifier, name) }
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

    context(context: Context)
    fun evaluate(): Value

    data class Literal(
        val value: Value,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitLiteral(this)

        context(context: Context)
        override fun evaluate(): Value = value
    }

    data class Column(
        val name: String,
        val qualifier: String? = null,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitColumn(this)

        context(context: Context)
        override fun evaluate(): Value {
            val [name, qualifier] = this
            return context.resolve(name, qualifier)
        }
    }

    data class Function(
        val name: String,
        val arguments: List<Expression>,
        val star: Boolean = false,
        val distinct: Boolean = false,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitFunction(this)

        context(context: Context)
        override fun evaluate(): Value = throw Failure("Aggregate function '${name.uppercase()}' is only allowed in a grouped SELECT")
    }

    data class Binary(
        val left: Expression,
        val operator: Operator,
        val right: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitBinary(this)

        context(context: Context)
        override fun evaluate(): Value =
            when (operator) {
                Operator.AND -> evaluateAnd()
                Operator.OR -> evaluateOr()
                Operator.EQUAL -> evaluateComparison()
                Operator.NOT_EQUAL -> evaluateComparison()
                Operator.LESS_THAN -> evaluateComparison()
                Operator.LESS_THAN_OR_EQUAL -> evaluateComparison()
                Operator.GREATER_THAN -> evaluateComparison()
                Operator.GREATER_THAN_OR_EQUAL -> evaluateComparison()
                Operator.PLUS -> evaluateArithmetic()
                Operator.MINUS -> evaluateArithmetic()
                Operator.MULTIPLY -> evaluateArithmetic()
                Operator.DIVIDE -> evaluateArithmetic()
                Operator.CONCATENATE -> evaluateConcat()
            }
    }

    data class Not(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitNot(this)

        context(context: Context)
        override fun evaluate(): Value {
            val value = operand.evaluate().asBooleanOrNull("NOT")
            return if (value == null) Value.Null else Value.Boolean(!value)
        }
    }

    data class Minus(
        val operand: Expression,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitMinus(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateMinus()
    }

    data class IsNull(
        val operand: Expression,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitIsNull(this)

        context(context: Context)
        override fun evaluate(): Value {
            val [operand, negated] = this
            val value = operand.evaluate()
            return Value.Boolean(value is Value.Null != negated)
        }
    }

    data class In(
        val operand: Expression,
        val elements: List<Expression>,
        val subquery: Statement.Query?,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitIn(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateIn()
    }

    data class Between(
        val operand: Expression,
        val low: Expression,
        val high: Expression,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitBetween(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateBetween()
    }

    data class Like(
        val operand: Expression,
        val pattern: Expression,
        val escape: Expression?,
        val negated: Boolean,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitLike(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateLike()
    }

    data class Exists(
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitExists(this)

        context(context: Context)
        override fun evaluate(): Value {
            val rows = context.requireSubqueryRunner().execute(query, context)
            return Value.Boolean(rows.isNotEmpty())
        }
    }

    data class Subquery(
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitSubquery(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateScalarSubquery()
    }

    data class Quantified(
        val left: Expression,
        val operator: Operator,
        val quantifier: Quantifier,
        val query: Statement.Query,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitQuantified(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateQuantified()
    }

    data class Case(
        val operand: Expression?,
        val whens: List<CaseWhen>,
        val elseResult: Expression?,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitCase(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateCase()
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

        context(context: Context)
        override fun evaluate(): Value {
            val [operand, target] = this
            return castValue(operand.evaluate(), target)
        }
    }

    data class ScalarFunction(
        val name: String,
        val arguments: List<Expression>,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitScalarFunction(this)

        context(context: Context)
        override fun evaluate(): Value = evaluateScalarFunction()
    }

    data object DefaultValue : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitDefaultValue(this)

        context(context: Context)
        override fun evaluate(): Value = throw Failure("DEFAULT is only allowed in INSERT or UPDATE")
    }

    data class Placeholder(
        val index: Int,
    ) : Expression {
        override fun <R> accept(visitor: Visitor<R>): R = visitor.visitPlaceholder(this)

        context(context: Context)
        override fun evaluate(): Value = throw Failure("Missing value for parameter ${index + 1}")
    }

    enum class Operator(
        val symbol: String,
    ) {
        AND("AND"),
        OR("OR"),
        EQUAL("="),
        NOT_EQUAL("<>"),
        LESS_THAN("<"),
        LESS_THAN_OR_EQUAL("<="),
        GREATER_THAN(">"),
        GREATER_THAN_OR_EQUAL(">="),
        PLUS("+"),
        MINUS("-"),
        MULTIPLY("*"),
        DIVIDE("/"),
        CONCATENATE("||"),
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

        fun visitPlaceholder(expression: Placeholder): R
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
            val [name, qualifier] = expression
            val prefix = qualifier?.let { "$it." } ?: ""
            return "$prefix$name"
        }

        override fun visitFunction(expression: Function): String {
            val [name, functionArguments, star, distinct] = expression
            val arguments =
                when {
                    star -> {
                        "*"
                    }

                    distinct -> {
                        val rendered = functionArguments.joinToString(", ") { it.accept(this) }
                        "DISTINCT $rendered"
                    }

                    else -> {
                        functionArguments.joinToString(", ") { it.accept(this) }
                    }
                }
            return "${name.uppercase()}($arguments)"
        }

        override fun visitBinary(expression: Binary): String {
            val [left, operator, right] = expression
            return "(${left.accept(this)} ${operator.symbol} ${right.accept(this)})"
        }

        override fun visitNot(expression: Not): String = "NOT ${expression.operand.accept(this)}"

        override fun visitMinus(expression: Minus): String = "(-${expression.operand.accept(this)})"

        override fun visitIsNull(expression: IsNull): String {
            val [operand, isNegated] = expression
            val negated = if (isNegated) "NOT " else ""
            return "(${operand.accept(this)} IS ${negated}NULL)"
        }

        override fun visitIn(expression: In): String {
            val [operandExpression, elements, subquery, isNegated] = expression
            val negated = if (isNegated) "NOT " else ""
            val operand = operandExpression.accept(this)
            return if (subquery != null) {
                "($operand ${negated}IN (${subquery.toSql()}))"
            } else {
                val rendered = elements.joinToString(", ") { it.accept(this) }
                "($operand ${negated}IN ($rendered))"
            }
        }

        override fun visitBetween(expression: Between): String {
            val [operandExpression, lowExpression, highExpression, isNegated] = expression
            val negated = if (isNegated) "NOT " else ""
            val operand = operandExpression.accept(this)
            val low = lowExpression.accept(this)
            val high = highExpression.accept(this)
            return "($operand ${negated}BETWEEN $low AND $high)"
        }

        override fun visitLike(expression: Like): String {
            val [operandExpression, patternExpression, escape, isNegated] = expression
            val negated = if (isNegated) "NOT " else ""
            val operand = operandExpression.accept(this)
            val pattern = patternExpression.accept(this)
            val suffix = if (escape == null) "" else " ESCAPE ${escape.accept(this)}"
            return "($operand ${negated}LIKE $pattern$suffix)"
        }

        override fun visitExists(expression: Exists): String = "EXISTS (${expression.query.toSql()})"

        override fun visitSubquery(expression: Subquery): String = "(${expression.query.toSql()})"

        override fun visitQuantified(expression: Quantified): String {
            val [leftExpression, operator, quantifier, query] = expression
            val left = leftExpression.accept(this)
            return "($left ${operator.symbol} ${quantifier.name} (${query.toSql()}))"
        }

        override fun visitCase(expression: Case): String =
            buildString {
                val [operand, whens, elseResult] = expression
                append("CASE")
                operand?.let {
                    append(" ")
                    append(it.accept(this@Printer))
                }
                whens.forEach { [condition, result] ->
                    append(" WHEN ")
                    append(condition.accept(this@Printer))
                    append(" THEN ")
                    append(result.accept(this@Printer))
                }
                elseResult?.let {
                    append(" ELSE ")
                    append(it.accept(this@Printer))
                }
                append(" END")
            }

        override fun visitCast(expression: Cast): String {
            val [operand, target] = expression
            return "CAST(${operand.accept(this)} AS $target)"
        }

        override fun visitScalarFunction(expression: ScalarFunction): String {
            val [name, functionArguments] = expression
            val arguments = functionArguments.joinToString(", ") { it.accept(this) }
            return "${name.uppercase()}($arguments)"
        }

        override fun visitDefaultValue(expression: DefaultValue): String = "DEFAULT"

        override fun visitPlaceholder(expression: Placeholder): String = "?"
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

context(context: Context)
private fun Expression.Binary.evaluateAnd(): Value {
    val [left, operator, right] = this
    val leftValue = left.evaluate().asBooleanOrNull(operator.symbol)
    if (leftValue == false) return Value.Boolean(false)
    val rightValue = right.evaluate().asBooleanOrNull(operator.symbol)
    if (rightValue == false) return Value.Boolean(false)
    return if (leftValue == true && rightValue == true) Value.Boolean(true) else Value.Null
}

context(context: Context)
private fun Expression.Binary.evaluateOr(): Value {
    val [left, operator, right] = this
    val leftValue = left.evaluate().asBooleanOrNull(operator.symbol)
    if (leftValue == true) return Value.Boolean(true)
    val rightValue = right.evaluate().asBooleanOrNull(operator.symbol)
    if (rightValue == true) return Value.Boolean(true)
    return if (leftValue == false && rightValue == false) Value.Boolean(false) else Value.Null
}

context(context: Context)
private fun Expression.Binary.evaluateComparison(): Value {
    val [left, operator, right] = this
    val leftValue = left.evaluate()
    val rightValue = right.evaluate()
    val result = compareNullable(leftValue, rightValue, operator)
    return if (result == null) Value.Null else Value.Boolean(result)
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
        Expression.Operator.EQUAL -> comparison == 0
        Expression.Operator.NOT_EQUAL -> comparison != 0
        Expression.Operator.LESS_THAN -> comparison < 0
        Expression.Operator.LESS_THAN_OR_EQUAL -> comparison <= 0
        Expression.Operator.GREATER_THAN -> comparison > 0
        Expression.Operator.GREATER_THAN_OR_EQUAL -> comparison >= 0
        else -> error("Operator '${operator.symbol}' is not a comparison")
    }

context(context: Context)
private fun Expression.Binary.evaluateArithmetic(): Value {
    val [left, operator, right] = this
    val leftValue = left.evaluate()
    val rightValue = right.evaluate()
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    return when {
        leftValue is Value.Integer && rightValue is Value.Integer -> {
            integerArithmetic(leftValue.value, rightValue.value)
        }

        leftValue is Value.Real || rightValue is Value.Real -> {
            if (isNumeric(leftValue) && isNumeric(rightValue)) {
                realArithmetic(leftValue, rightValue)
            } else {
                throw Failure("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
            }
        }

        isNumeric(leftValue) && isNumeric(rightValue) -> {
            decimalArithmetic(leftValue, rightValue)
        }

        else -> {
            throw Failure("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
        }
    }
}

private fun isNumeric(value: Value): Boolean = value is Value.Integer || value is Value.Decimal || value is Value.Real

private fun Expression.Binary.realArithmetic(
    leftValue: Value,
    rightValue: Value,
): Value {
    val [_, operator, _] = this
    val leftDouble = toDoubleValue(leftValue)
    val rightDouble = toDoubleValue(rightValue)
    if (operator == Expression.Operator.DIVIDE && rightDouble == 0.0) {
        return Value.Null
    }
    val result =
        when (operator) {
            Expression.Operator.PLUS -> leftDouble + rightDouble
            Expression.Operator.MINUS -> leftDouble - rightDouble
            Expression.Operator.MULTIPLY -> leftDouble * rightDouble
            Expression.Operator.DIVIDE -> leftDouble / rightDouble
            else -> error("Operator '${operator.symbol}' is not arithmetic")
        }
    return Value.Real(result)
}

private fun toDoubleValue(value: Value): Double =
    when (value) {
        is Value.Integer -> value.value.toDouble()
        is Value.Decimal -> value.value.toDouble()
        is Value.Real -> value.value
        else -> error("Value $value is not numeric")
    }

private fun fail(
    message: String,
    cause: Throwable? = null,
): Nothing = throw Failure(message, cause = cause)

private fun Expression.Binary.integerArithmetic(
    leftValue: Long,
    rightValue: Long,
): Value {
    val [_, operator, _] = this
    if (operator == Expression.Operator.DIVIDE && rightValue == 0L) {
        return Value.Null
    }
    if (operator == Expression.Operator.DIVIDE && leftValue == Long.MIN_VALUE && rightValue == -1L) {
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
        } catch (exception: ArithmeticException) {
            fail("Integer overflow in '${operator.symbol}'", exception)
        }
    return Value.Integer(result)
}

private fun Expression.Binary.decimalArithmetic(
    leftValue: Value,
    rightValue: Value,
): Value {
    val [_, operator, _] = this
    val leftDecimal = toDecimal(leftValue)
    val rightDecimal = toDecimal(rightValue)
    if (operator == Expression.Operator.DIVIDE && rightDecimal.compareTo(BigDecimal.ZERO) == 0) {
        return Value.Null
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
        is Value.Integer -> BigDecimal.valueOf(value.value)
        is Value.Decimal -> value.value
        is Value.Real -> BigDecimal.valueOf(value.value)
        else -> error("Value $value is not numeric")
    }

context(context: Context)
private fun Expression.Binary.evaluateConcat(): Value {
    val [left, operator, right] = this
    val leftValue = left.evaluate()
    val rightValue = right.evaluate()
    if (leftValue is Value.Null || rightValue is Value.Null) return Value.Null
    if (leftValue is Value.Text && rightValue is Value.Text) {
        return Value.Text(leftValue.value + rightValue.value)
    }
    throw Failure("Cannot apply '${operator.symbol}' to $leftValue and $rightValue")
}

context(context: Context)
private fun Expression.Minus.evaluateMinus(): Value =
    when (val value = operand.evaluate()) {
        is Value.Null -> {
            Value.Null
        }

        is Value.Integer -> {
            val result =
                try {
                    Math.negateExact(value.value)
                } catch (exception: ArithmeticException) {
                    throw Failure("Integer overflow in '-'", cause = exception)
                }
            Value.Integer(result)
        }

        is Value.Decimal -> {
            Value.Decimal(value.value.negate())
        }

        is Value.Real -> {
            Value.Real(-value.value)
        }

        else -> {
            throw Failure("Cannot apply '-' to $value")
        }
    }

private fun Context.requireSubqueryRunner(): Runner = runner ?: throw Failure("Subquery is not supported in this context")

private fun singleColumnValues(rows: List<Row>): List<Value> =
    rows.map { [values] ->
        if (values.size != 1) {
            throw Failure("Subquery must return exactly one column")
        }
        values.single()
    }

context(context: Context)
private fun Expression.In.evaluateIn(): Value {
    val [operand, elements, subquery, negated] = this
    val operandValue = operand.evaluate()
    val candidates =
        if (subquery != null) {
            val rows = context.requireSubqueryRunner().execute(subquery, context)
            singleColumnValues(rows)
        } else {
            elements.map { it.evaluate() }
        }
    val matched =
        candidates.any { candidate ->
            operandValue !is Value.Null && candidate !is Value.Null && compare(operandValue, candidate) == 0
        }
    val sawNull = candidates.any { operandValue is Value.Null || it is Value.Null }
    return when {
        matched -> Value.Boolean(!negated)
        sawNull -> Value.Null
        else -> Value.Boolean(negated)
    }
}

context(context: Context)
private fun Expression.Between.evaluateBetween(): Value {
    val [operand, low, high, negated] = this
    val operandValue = operand.evaluate()
    val lowValue = low.evaluate()
    val highValue = high.evaluate()
    val lower = compareNullable(operandValue, lowValue, Expression.Operator.GREATER_THAN_OR_EQUAL)
    val upper = compareNullable(operandValue, highValue, Expression.Operator.LESS_THAN_OR_EQUAL)
    val result: Boolean? =
        when {
            lower == false || upper == false -> false
            lower == null || upper == null -> null
            else -> true
        }
    return if (result == null) Value.Null else Value.Boolean(if (negated) !result else result)
}

context(context: Context)
private fun Expression.Like.evaluateLike(): Value {
    val [operandExpression, patternExpression, escape, negated] = this
    val operandValue = operandExpression.evaluate()
    val patternValue = patternExpression.evaluate()
    val escapeValue = escape?.evaluate()
    if (operandValue is Value.Null || patternValue is Value.Null) return Value.Null
    if (escapeValue is Value.Null) return Value.Null
    val operand = (operandValue as? Value.Text)?.value ?: throw Failure("LIKE requires TEXT values, got $operandValue")
    val pattern = (patternValue as? Value.Text)?.value ?: throw Failure("LIKE requires TEXT values, got $patternValue")
    val escapeChar = likeEscapeChar(escapeValue)
    val matched = likePatternToRegex(pattern, escapeChar).matches(operand)
    return Value.Boolean(if (negated) !matched else matched)
}

private fun likeEscapeChar(escapeValue: Value?): Char =
    when (escapeValue) {
        null -> {
            '\\'
        }

        is Value.Text -> {
            val [value] = escapeValue
            if (value.length != 1) {
                throw Failure("LIKE ESCAPE must be a single character")
            }
            value[0]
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
        when (val symbol = pattern[index]) {
            escape -> {
                if (index + 1 >= pattern.length) {
                    throw Failure("LIKE pattern must not end with escape character")
                }
                builder.append(Regex.escape(pattern[index + 1].toString()))
                index++
            }

            '%' -> {
                builder.append(".*")
            }

            '_' -> {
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

context(context: Context)
private fun Expression.Subquery.evaluateScalarSubquery(): Value {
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

context(context: Context)
private fun Expression.Quantified.evaluateQuantified(): Value {
    val [left, operator, quantifier, query] = this
    val leftValue = left.evaluate()
    val rows = context.requireSubqueryRunner().execute(query, context)
    val values = singleColumnValues(rows)
    val results = values.map { compareNullable(leftValue, it, operator) }
    val result: Boolean? =
        when (quantifier) {
            Expression.Quantifier.ANY -> {
                when {
                    true in results -> true
                    null in results -> null
                    else -> false
                }
            }

            Expression.Quantifier.ALL -> {
                when {
                    false in results -> false
                    null in results -> null
                    else -> true
                }
            }
        }
    return if (result == null) Value.Null else Value.Boolean(result)
}

context(context: Context)
private fun Expression.Case.evaluateCase(): Value {
    val [operand, whens, elseResult] = this
    val operandValue = operand?.evaluate()
    val matched =
        whens.firstOrNull { [condition, _] ->
            if (operandValue != null) {
                isEqualTrue(operandValue, condition.evaluate())
            } else {
                condition.evaluate().asBooleanOrNull("CASE") == true
            }
        }
    return matched?.result?.evaluate() ?: elseResult?.evaluate() ?: Value.Null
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
        is Type.INTEGER -> castToInteger(value)
        is Type.REAL -> castToReal(value)
        is Type.DECIMAL -> castToDecimal(value, target)
        is Type.BOOLEAN -> castToBoolean(value)
        is Type.DATE -> castToDate(value)
        is Type.TIME -> castToTime(value)
        is Type.TIMESTAMP -> castToTimestamp(value)
        is Type.TEXT, is Type.VARCHAR, is Type.CHARACTER -> Value.Text(valueToText(value))
    }
}

private fun valueToText(value: Value): String =
    when (value) {
        is Value.Text -> value.value
        is Value.Integer -> value.value.toString()
        is Value.Decimal -> value.value.toPlainString()
        is Value.Boolean -> value.value.toString()
        is Value.Date -> value.value.toString()
        is Value.Time -> value.value.toString()
        is Value.Timestamp -> value.value.toString().replace('T', ' ')
        is Value.Blob -> value.toString()
        is Value.Real -> value.toString()
        is Value.Null -> "NULL"
    }

private fun castToReal(value: Value): Value =
    when (value) {
        is Value.Real -> {
            value
        }

        is Value.Integer -> {
            Value.Real(value.value.toDouble())
        }

        is Value.Decimal -> {
            Value.Real(value.value.toDouble())
        }

        is Value.Text -> {
            val parsed = value.value.trim().toDoubleOrNull() ?: throw Failure("Cannot cast $value to REAL")
            Value.Real(parsed)
        }

        else -> {
            throw Failure("Cannot cast $value to REAL")
        }
    }

private fun castToInteger(value: Value): Value =
    when (value) {
        is Value.Integer -> value
        is Value.Decimal -> decimalToInteger(value)
        is Value.Real -> realToInteger(value)
        is Value.Text -> textToInteger(value)
        else -> cannotCastInteger(value)
    }

private fun decimalToInteger(value: Value.Decimal): Value {
    val result =
        try {
            value.value.toBigInteger().longValueExact()
        } catch (exception: ArithmeticException) {
            cannotCastInteger(value, cause = exception)
        }
    return Value.Integer(result)
}

private fun realToInteger(value: Value.Real): Value {
    val result =
        try {
            BigDecimal.valueOf(value.value).toBigInteger().longValueExact()
        } catch (exception: RuntimeException) {
            cannotCastInteger(value, cause = exception)
        }
    return Value.Integer(result)
}

private fun textToInteger(value: Value.Text): Value {
    val result =
        try {
            BigDecimal(value.value.trim()).toBigInteger().longValueExact()
        } catch (exception: RuntimeException) {
            cannotCastInteger(value, cause = exception)
        }
    return Value.Integer(result)
}

private fun cannotCastInteger(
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
    val [precision, scale] = target
    val raw =
        when (value) {
            is Value.Integer -> BigDecimal.valueOf(value.value)
            is Value.Decimal -> value.value
            is Value.Text -> textToDecimal(value)
            else -> cannotCastDecimal(value, target)
        }
    val scaled = raw.setScale(scale, RoundingMode.HALF_UP)
    if (scaled.precision() - scaled.scale() > precision - scale) {
        cannotCastDecimal(value, target)
    }
    return Value.Decimal(scaled)
}

private fun textToDecimal(value: Value.Text): BigDecimal {
    val parsed =
        try {
            BigDecimal(value.value.trim())
        } catch (exception: NumberFormatException) {
            cannotCastDecimal(value, cause = exception)
        }
    return parsed
}

private fun castToBoolean(value: Value): Value =
    when (value) {
        is Value.Boolean -> value
        is Value.Text -> textToBoolean(value)
        else -> throw Failure("Cannot cast $value to BOOL")
    }

private fun textToBoolean(value: Value.Text): Value =
    when (value.value.trim().uppercase()) {
        "TRUE" -> Value.Boolean(true)
        "FALSE" -> Value.Boolean(false)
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
        } catch (exception: IllegalArgumentException) {
            throw Failure("Cannot cast $value to DATE", cause = exception)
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
        } catch (exception: IllegalArgumentException) {
            throw Failure("Cannot cast $value to TIME", cause = exception)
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
        } catch (exception: IllegalArgumentException) {
            throw Failure("Cannot cast $value to TIMESTAMP", cause = exception)
        }
    return Value.Timestamp(parsed)
}

context(context: Context)
private fun Expression.ScalarFunction.evaluateScalarFunction(): Value {
    val functionName = name.uppercase()
    if (functionName !in SCALAR_FUNCTIONS && functionName !in TRIM_FUNCTIONS) {
        throw Failure("Unknown function: $functionName")
    }
    return when (functionName) {
        "COALESCE" -> evaluateCoalesce()
        "NULLIF" -> evaluateNullif()
        else -> evaluateStrictScalar(functionName)
    }
}

context(context: Context)
private fun Expression.ScalarFunction.evaluateCoalesce(): Value {
    val [_, arguments] = this
    if (arguments.isEmpty()) {
        throw Failure("COALESCE expects at least one argument")
    }
    return arguments.firstNotNullOfOrNull { argument -> argument.evaluate().takeIf { it !is Value.Null } }
        ?: Value.Null
}

context(context: Context)
private fun Expression.ScalarFunction.evaluateNullif(): Value {
    val [_, arguments] = this
    if (arguments.size != 2) {
        throw Failure("NULLIF expects two arguments")
    }
    val leftValue = arguments[0].evaluate()
    val rightValue = arguments[1].evaluate()
    if (leftValue is Value.Null) return Value.Null
    if (rightValue is Value.Null) return leftValue
    return if (compare(leftValue, rightValue) == 0) Value.Null else leftValue
}

context(context: Context)
private fun Expression.ScalarFunction.evaluateStrictScalar(functionName: String): Value {
    val [_, arguments] = this
    requireScalarArity(functionName, arguments.size)
    val values = arguments.map { it.evaluate() }
    if (values.any { it is Value.Null }) return Value.Null
    return when (functionName) {
        "UPPER" -> Value.Text(values[0].requireText(functionName).uppercase())
        "LOWER" -> Value.Text(values[0].requireText(functionName).lowercase())
        "LENGTH", "CHAR_LENGTH" -> Value.Integer(values[0].requireText(functionName).length.toLong())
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
    (this as? Value.Text)?.value ?: throw Failure("$functionName requires TEXT values, got $this")

private fun Value.requireInteger(functionName: String): Int {
    val integer = (this as? Value.Integer)?.value ?: throw Failure("$functionName requires INT values, got $this")
    return try {
        Math.toIntExact(integer)
    } catch (exception: ArithmeticException) {
        throw Failure("$functionName requires INT values, got $this", cause = exception)
    }
}

private fun absValue(value: Value): Value =
    when (value) {
        is Value.Integer -> {
            val result =
                try {
                    Math.absExact(value.value)
                } catch (exception: ArithmeticException) {
                    throw Failure("Integer overflow in 'ABS'", cause = exception)
                }
            Value.Integer(result)
        }

        is Value.Decimal -> {
            Value.Decimal(value.value.abs())
        }

        is Value.Real -> {
            Value.Real(kotlin.math.abs(value.value))
        }

        else -> {
            throw Failure("ABS requires INT or DECIMAL values, got $value")
        }
    }

private fun substringValue(values: List<Value>): Value {
    val text = values[0].requireText(SUBSTRING)
    val start = values[1].requireInteger(SUBSTRING)
    if (start < 1) {
        throw Failure("SUBSTRING start must be positive")
    }
    val from = start - 1
    if (from >= text.length) return Value.Text("")
    val remaining = text.length - from
    val lengthArgument = if (values.size > 2) values[2].requireInteger(SUBSTRING) else null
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
    return Value.Integer(if (index < 0) 0L else (index + 1).toLong())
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

internal fun Value.asBooleanOrNull(operator: String): Boolean? =
    when (this) {
        is Value.Boolean -> value
        is Value.Null -> null
        else -> throw Failure("Operator '$operator' requires a boolean, got $this")
    }

internal fun Value.asPredicate(operator: String): Boolean = asBooleanOrNull(operator) == true
