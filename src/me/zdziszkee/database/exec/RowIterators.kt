package me.zdziszkee.database.exec

import me.zdziszkee.database.api.RowIterator
import me.zdziszkee.database.data.Row

private fun Iterator<Row>.asRowIterator(): RowIterator =
    object : RowIterator {
        override fun hasNext(): Boolean = this@asRowIterator.hasNext()

        override fun next(): Row = this@asRowIterator.next()
    }

// These iterators avoid `by` delegation on purpose: RowIterator extends the Java
// Iterator, and interface delegation does not forward Java default methods
// (remove, forEachRemaining), which the IDE inspection flags.

internal class TableScanIterator(
    rows: List<Row>,
) : RowIterator {
    private val delegate = rows.iterator().asRowIterator()

    override fun hasNext(): Boolean = delegate.hasNext()

    override fun next(): Row = delegate.next()
}

internal class FilterIterator(
    source: RowIterator,
    predicate: (Row) -> Boolean,
) : RowIterator {
    private val delegate =
        source
            .asSequence()
            .filter(predicate)
            .iterator()
            .asRowIterator()

    override fun hasNext(): Boolean = delegate.hasNext()

    override fun next(): Row = delegate.next()
}

internal class ProjectionIterator(
    source: RowIterator,
    projector: (Row) -> Row,
) : RowIterator {
    private val delegate =
        source
            .asSequence()
            .map(projector)
            .iterator()
            .asRowIterator()

    override fun hasNext(): Boolean = delegate.hasNext()

    override fun next(): Row = delegate.next()
}
