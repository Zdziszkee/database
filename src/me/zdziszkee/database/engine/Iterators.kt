package me.zdziszkee.database.engine

import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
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

/**
 * Keeps [span] open for the lifetime of the lazy pipeline: it ends when the source is
 * exhausted, or when iteration fails, in which case the failure is recorded on the span.
 */
internal class Traced(
    private val span: Span,
    private val source: Iterator<Row>,
) : Iterator<Row> {
    @Suppress("TooGenericExceptionCaught") // Every iteration failure must be recorded and rethrown.
    override fun hasNext(): Boolean =
        try {
            source.hasNext().also { hasNext -> if (!hasNext) span.end() }
        } catch (error: Throwable) {
            fail(error)
        }

    @Suppress("TooGenericExceptionCaught") // Every iteration failure must be recorded and rethrown.
    override fun next(): Row {
        if (!hasNext()) throw NoSuchElementException()
        return try {
            source.next()
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun fail(error: Throwable): Nothing {
        span.setStatus(StatusCode.ERROR, error.message ?: error::class.simpleName ?: "error")
        span.recordException(error)
        span.end()
        throw error
    }
}
