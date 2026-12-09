package me.zdziszkee.database.exec

import me.zdziszkee.database.api.RowIterator
import me.zdziszkee.database.data.Row

abstract class AbstractRowIterator : RowIterator {
    private var nextRow: Row? = null
    private var computed = false

    protected abstract fun computeNext(): Row?

    override fun hasNext(): Boolean {
        if (!computed) {
            nextRow = computeNext()
            computed = true
        }
        return nextRow != null
    }

    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        val row = nextRow!!
        nextRow = null
        computed = false
        return row
    }
}

class TableScanIterator(
    private val rows: List<Row>,
) : AbstractRowIterator() {
    private var index = 0

    override fun computeNext(): Row? = if (index < rows.size) rows[index++] else null
}

class FilterIterator(
    private val source: RowIterator,
    private val predicate: (Row) -> Boolean,
) : AbstractRowIterator() {
    override fun computeNext(): Row? {
        while (source.hasNext()) {
            val row = source.next()
            if (predicate(row)) return row
        }
        return null
    }
}

class ProjectionIterator(
    private val source: RowIterator,
    private val projector: (Row) -> Row,
) : AbstractRowIterator() {
    override fun computeNext(): Row? = if (source.hasNext()) projector(source.next()) else null
}
