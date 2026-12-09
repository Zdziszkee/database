package me.zdziszkee.database.engine

import me.zdziszkee.database.data.Row

// These iterators avoid `by` delegation on purpose: Iterator is the Java one under
// the hood, and interface delegation does not forward its default methods
// (remove, forEachRemaining), which the IDE inspection flags.

internal class Scan(
    rows: List<Row>,
) : Iterator<Row> {
    private val source = rows.iterator()

    override fun hasNext(): Boolean = source.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return source.next()
    }
}

internal class Filter(
    source: Iterator<Row>,
    predicate: (Row) -> Boolean,
) : Iterator<Row> {
    private val matches = source.asSequence().filter(predicate).iterator()

    override fun hasNext(): Boolean = matches.hasNext()

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return matches.next()
    }
}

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
