package me.zdziszkee.database.frontend

import me.zdziszkee.database.storage.Value
import java.math.BigDecimal

/**
 * A total order over values used by ORDER BY, MIN and MAX.
 *
 * NULL sorts last in ascending order and is incomparable with nothing; values of
 * different non-null types have no defined order and are rejected.
 */
internal fun compare(
    left: Value,
    right: Value,
): Int =
    when {
        left is Value.Null && right is Value.Null -> {
            0
        }

        left is Value.Null -> {
            1
        }

        right is Value.Null -> {
            -1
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
        is Value.Int, is Value.Decimal -> {
            numeric(left, right)
        }

        is Value.Text -> {
            text(left, right)
        }

        is Value.Bool -> {
            bool(left, right)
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

        is Value.Null -> {
            1
        }
    }

private fun numeric(
    left: Value,
    right: Value,
): Int =
    when {
        left is Value.Int && right is Value.Int -> {
            left.value.compareTo(right.value)
        }

        left is Value.Decimal && right is Value.Decimal -> {
            left.value.compareTo(right.value)
        }

        left is Value.Int && right is Value.Decimal -> {
            BigDecimal.valueOf(left.value.toLong()).compareTo(right.value)
        }

        left is Value.Decimal && right is Value.Int -> {
            left.value.compareTo(BigDecimal.valueOf(right.value.toLong()))
        }

        else -> {
            fail(left, right)
        }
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

private fun bool(
    left: Value.Bool,
    right: Value,
): Int =
    if (right is Value.Bool) {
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
