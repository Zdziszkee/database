package me.zdziszkee.database.api

sealed interface QueryResult {
    data class Rows(
        val columns: List<String>,
        val rows: RowIterator,
    ) : QueryResult

    data class Command(
        val message: String,
    ) : QueryResult
}
