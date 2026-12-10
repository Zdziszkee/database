package me.zdziszkee.database.frontend

import me.zdziszkee.database.storage.Value

/**
 * A total order over values used by ORDER BY, MIN and MAX.
 *
 * NULL sorts last in ascending order and is incomparable with nothing; values of
 * different non-null types have no defined order and are rejected.
 */
internal fun compareValues(
    left: Value,
    right: Value,
): Int =
    when {
        left is Value.Null && right is Value.Null -> 0
        left is Value.Null -> 1
        right is Value.Null -> -1
        left is Value.Int && right is Value.Int -> left.value.compareTo(right.value)
        left is Value.Text && right is Value.Text -> left.value.compareTo(right.value)
        left is Value.Bool && right is Value.Bool -> left.value.compareTo(right.value)
        else -> throw SqlException("Cannot compare $left with $right")
    }
