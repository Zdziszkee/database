package me.zdziszkee.database.frontend

import me.zdziszkee.database.storage.Value
import java.math.BigDecimal

internal fun compare(
    left: Value,
    right: Value,
): Int =
    when {
        left is Value.Null && right is Value.Null -> {
            0
        }

        left is Value.Null -> {
            -1
        }

        right is Value.Null -> {
            1
        }

        else -> {
            compareNonNull(left, right)
        }
    }

private fun compareNonNull(
    left: Value,
    right: Value,
): Int =
    when (left) {
        is Value.Integer, is Value.Decimal -> {
            numeric(left, right)
        }

        is Value.Text -> {
            text(left, right)
        }

        is Value.Boolean -> {
            boolean(left, right)
        }

        is Value.Real -> {
            real(left, right)
        }

        is Value.Date -> {
            date(left, right)
        }

        is Value.Time -> {
            time(left, right)
        }

        is Value.Timestamp -> {
            timestamp(left, right)
        }

        is Value.Blob -> {
            blob(left, right)
        }

        else -> {
            error("compareNonNull called with NULL")
        }
    }

private fun blob(
    left: Value.Blob,
    right: Value,
): Int {
    if (right !is Value.Blob) return 1
    val mine = left.value
    val theirs = right.value
    var result = 0
    var index = 0
    while (result == 0 && index < minOf(mine.size, theirs.size)) {
        result = (mine[index].toInt() and 0xff).compareTo(theirs[index].toInt() and 0xff)
        index++
    }
    if (result == 0) result = mine.size.compareTo(theirs.size)
    return result
}

private fun numeric(
    left: Value,
    right: Value,
): Int =
    when {
        left is Value.Integer && right is Value.Integer -> {
            left.value.compareTo(right.value)
        }

        left is Value.Decimal && right is Value.Decimal -> {
            left.value.compareTo(right.value)
        }

        left is Value.Integer && right is Value.Decimal -> {
            BigDecimal.valueOf(left.value).compareTo(right.value)
        }

        left is Value.Decimal && right is Value.Integer -> {
            left.value.compareTo(BigDecimal.valueOf(right.value))
        }

        right is Value.Real -> {
            numericDouble(left).compareTo(right.value)
        }

        else -> {
            fail(left, right)
        }
    }

private fun real(
    left: Value.Real,
    right: Value,
): Int =
    when (right) {
        is Value.Real -> left.value.compareTo(right.value)
        is Value.Integer, is Value.Decimal -> left.value.compareTo(numericDouble(right))
        else -> fail(left, right)
    }

private fun numericDouble(value: Value): Double =
    when (value) {
        is Value.Integer -> value.value.toDouble()
        is Value.Decimal -> value.value.toDouble()
        is Value.Real -> value.value
        else -> fail(value, value)
    }

private fun text(
    left: Value.Text,
    right: Value,
): Int =
    if (right is Value.Text) {
        left.value.compareTo(right.value)
    } else {
        fail(left, right)
    }

private fun boolean(
    left: Value.Boolean,
    right: Value,
): Int =
    if (right is Value.Boolean) {
        left.value.compareTo(right.value)
    } else {
        fail(left, right)
    }

private fun date(
    left: Value.Date,
    right: Value,
): Int =
    if (right is Value.Date) {
        left.value.compareTo(right.value)
    } else {
        fail(left, right)
    }

private fun time(
    left: Value.Time,
    right: Value,
): Int =
    if (right is Value.Time) {
        left.value.compareTo(right.value)
    } else {
        fail(left, right)
    }

private fun timestamp(
    left: Value.Timestamp,
    right: Value,
): Int =
    if (right is Value.Timestamp) {
        left.value.compareTo(right.value)
    } else {
        fail(left, right)
    }

private fun fail(
    left: Value,
    right: Value,
): Nothing = throw Failure("Cannot compare $left with $right")
