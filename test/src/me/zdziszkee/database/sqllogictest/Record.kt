package me.zdziszkee.database.sqllogictest

internal enum class SortMode {
    NOSORT,
    ROWSORT,
    VALUESORT,
}

internal data class Condition(
    val engine: String,
    val skip: Boolean,
)

internal sealed interface Record {
    val line: Int
    val conditions: List<Condition>

    data class Statement(
        override val line: Int,
        override val conditions: List<Condition>,
        val expectError: Boolean,
        val sql: String,
        val hasErrorPattern: Boolean = false,
    ) : Record

    data class Query(
        override val line: Int,
        override val conditions: List<Condition>,
        val types: String,
        val sort: SortMode,
        val label: String?,
        val hashThreshold: Int,
        val sql: String,
        val expected: List<String>,
        val rowWise: Boolean = false,
    ) : Record

    data class Halt(
        override val line: Int,
        override val conditions: List<Condition>,
    ) : Record
}
