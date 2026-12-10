package me.zdziszkee.database.execution

import me.zdziszkee.database.storage.Row

// These iterators avoid `by` delegation on purpose: Iterator is the Java one under the
// hood, and interface delegation does not forward its default methods
// (remove, forEachRemaining), which the IDE inspection flags.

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
