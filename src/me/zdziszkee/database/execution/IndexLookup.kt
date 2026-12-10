package me.zdziszkee.database.execution

import me.zdziszkee.database.catalog.IndexEntry
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.storage.Value

/** A hash-index lookup chosen for a WHERE clause. */
internal data class IndexLookup(
    val indexName: String,
    val key: List<Value>,
)

/**
 * Picks the widest index whose every column is constrained by an equality
 * against a non-null literal in [where]. Returns null when a full scan is needed.
 */
internal fun chooseIndex(
    table: Table,
    indexes: List<IndexEntry>,
    where: Expression?,
): IndexLookup? {
    if (where == null) return null
    val equalities = conjuncts(where).mapNotNull { it.equality() }
    if (equalities.isEmpty()) return null
    val candidates = indexes.mapNotNull { indexLookup(table, it, equalities) }
    return candidates.maxByOrNull { it.second }?.first
}

private fun indexLookup(
    table: Table,
    entry: IndexEntry,
    equalities: List<Pair<String, Value>>,
): Pair<IndexLookup, Int>? {
    if (!entry.table.equals(table.name, ignoreCase = true)) return null
    val matches = entry.columns.map { column -> equalities.firstOrNull { it.first.equals(column, ignoreCase = true) } }
    if (matches.any { it == null }) return null
    val key = matches.filterNotNull().map { it.second }
    return IndexLookup(entry.name.lowercase(), key) to entry.columns.size
}

private fun conjuncts(expression: Expression): List<Expression> =
    if (expression is Expression.Binary && expression.operator == Expression.Operator.AND) {
        conjuncts(expression.left) + conjuncts(expression.right)
    } else {
        listOf(expression)
    }

private fun Expression.equality(): Pair<String, Value>? {
    if (this !is Expression.Binary || operator != Expression.Operator.EQ) return null
    val left = this.left
    val right = this.right
    return when {
        left is Expression.Column && right is Expression.Literal && right.value !is Value.Null -> left.name to right.value
        right is Expression.Column && left is Expression.Literal && left.value !is Value.Null -> right.name to left.value
        else -> null
    }
}
