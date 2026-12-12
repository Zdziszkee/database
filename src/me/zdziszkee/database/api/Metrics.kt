package me.zdziszkee.database.api

import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Gauge
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.model.registry.PrometheusRegistry
import java.util.Collections
import java.util.WeakHashMap

private const val MILLISECONDS_PER_SECOND = 1_000.0
private const val OPERATION_LABEL = "operation"
private const val STATUS_SUCCESS = "success"
private const val STATUS_ERROR = "error"

internal class Metrics private constructor(
    registry: PrometheusRegistry,
) {
    private val statementsExecuted: Counter =
        Counter
            .builder()
            .name("db_statements_executed")
            .help("Number of SQL statements executed")
            .labelNames(OPERATION_LABEL, "status")
            .register(registry)

    private val parseErrors: Counter =
        Counter
            .builder()
            .name("db_parse_errors")
            .help("Number of SQL texts that failed to lex or parse")
            .register(registry)

    private val rowsReturned: Counter =
        Counter
            .builder()
            .name("db_rows_returned")
            .help("Number of rows returned to the caller")
            .labelNames(OPERATION_LABEL)
            .register(registry)

    private val rowsInserted: Counter =
        Counter
            .builder()
            .name("db_rows_inserted")
            .help("Number of rows stored by INSERT statements")
            .register(registry)

    private val statementDuration: Histogram =
        Histogram
            .builder()
            .name("db_statement_duration_seconds")
            .help("Duration of SQL statement execution")
            .labelNames(OPERATION_LABEL)
            .register(registry)

    private val tables: Gauge =
        Gauge
            .builder()
            .name("db_tables")
            .help("Number of tables in the catalog")
            .register(registry)

    fun statement(
        operation: String,
        succeeded: Boolean,
    ) {
        statementsExecuted.labelValues(operation, if (succeeded) STATUS_SUCCESS else STATUS_ERROR).inc()
    }

    fun parseError() {
        parseErrors.inc()
    }

    fun duration(
        operation: String,
        milliseconds: Long,
    ) {
        statementDuration.labelValues(operation).observe(milliseconds / MILLISECONDS_PER_SECOND)
    }

    fun row(operation: String) {
        rowsReturned.labelValues(operation).inc()
    }

    fun inserted(count: Int) {
        if (count > 0) rowsInserted.inc(count.toDouble())
    }

    fun table(count: Int) {
        tables.set(count.toDouble())
    }

    companion object {
        // Metrics belong to the registry: several Database instances sharing one
        // registry (embedded servers, tests) must share the same metric objects.
        private val instances = Collections.synchronizedMap(WeakHashMap<PrometheusRegistry, Metrics>())

        fun forRegistry(registry: PrometheusRegistry): Metrics = instances.computeIfAbsent(registry) { Metrics(it) }
    }
}
