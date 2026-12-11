package me.zdziszkee.database.execution

import me.zdziszkee.database.storage.Row

internal class Project(
    source: Iterator<Row>,
    projector: (Row) -> Row,
) : Iterator<Row> {
    private val projected = source.asSequence().map(projector).iterator()

    override fun hasNext(): Boolean = projected.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return projected.next()
    }
}

internal class Take(
    private val source: Iterator<Row>,
    limit: Int,
) : Iterator<Row> {
    private var remaining = limit

    override fun hasNext(): Boolean = remaining > 0 && source.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        remaining--
        return source.next()
    }
}
