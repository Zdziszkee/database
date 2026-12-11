package me.zdziszkee.database.api

import me.zdziszkee.database.storage.Row

sealed interface Query

data class Command(
    val message: String,
) : Query

class Rows(
    val columns: List<String>,
    private val source: Iterator<Row>,
) : Query,
    Iterator<Row> {
    override fun hasNext(): Boolean = source.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return source.next()
    }
}
