package me.zdziszkee.database.execution

import me.zdziszkee.database.catalog.IndexEntry
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.storage.Value

internal data class Lookup(
    val name: String,
    val key: List<Value>,
)

internal fun pick(
    table: Table,
    indexes: List<IndexEntry>,
    where: Expression?,
): Lookup? {
    if (where == null) return null
    val equalities = conjuncts(where).mapNotNull { it.equality() }
    if (equalities.isEmpty()) return null
    val candidates = indexes.mapNotNull { candidate(table, it, equalities) }
    return candidates.maxByOrNull { it.second }?.first
}

private fun candidate(
    table: Table,
    entry: IndexEntry,
    equalities: List<Pair<String, Value>>,
): Pair<Lookup, Int>? {
    val [name, entryTable, columns] = entry
    if (!entryTable.equals(table.name, ignoreCase = true)) return null
    val matches = columns.map { column -> equalities.firstOrNull { it.first.equals(column, ignoreCase = true) } }
    if (matches.any { it == null }) return null
    val key = matches.mapNotNull { it?.second }
    return Lookup(name.lowercase(), key) to columns.size
}

private fun conjuncts(expression: Expression): List<Expression> =
    if (expression is Expression.Binary && expression.operator == Expression.Operator.AND) {
        val [left, _, right] = expression
        conjuncts(left) + conjuncts(right)
    } else {
        listOf(expression)
    }

private fun Expression.equality(): Pair<String, Value>? {
    if (this !is Expression.Binary || operator != Expression.Operator.EQUAL) return null
    val [left, _, right] = this
    return when {
        left is Expression.Column && right is Expression.Literal && right.value !is Value.Null -> {
            val [rightValue] = right
            left.name to rightValue
        }

        right is Expression.Column && left is Expression.Literal && left.value !is Value.Null -> {
            val [leftValue] = left
            right.name to leftValue
        }

        else -> {
            null
        }
    }
}
