package me.zdziszkee.database.exec

import me.zdziszkee.database.api.RowIterator
import me.zdziszkee.database.data.Row

private fun Iterator<Row>.asRowIterator(): RowIterator =
    object : RowIterator {
        override fun hasNext(): Boolean = this@asRowIterator.hasNext()

        override fun next(): Row = this@asRowIterator.next()
    }

internal class TableScanIterator(
    rows: List<Row>,
) : RowIterator by rows.iterator().asRowIterator()

internal class FilterIterator(
    source: RowIterator,
    predicate: (Row) -> Boolean,
) : RowIterator by
    source
        .asSequence()
        .filter(predicate)
        .iterator()
        .asRowIterator()

internal class ProjectionIterator(
    source: RowIterator,
    projector: (Row) -> Row,
) : RowIterator by
    source
        .asSequence()
        .map(projector)
        .iterator()
        .asRowIterator()
