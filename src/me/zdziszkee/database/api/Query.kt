package me.zdziszkee.database.api

import me.zdziszkee.database.storage.Row

/** What executing one SQL statement returns. */
sealed interface Query

/** A DDL or DML statement completed; [message] describes what happened. */
data class Command(
    val message: String,
) : Query

/** A row stream produced by SELECT, with the names of its projected [columns]. */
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
