package me.zdziszkee.database.api

import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.model.registry.PrometheusRegistry

private const val MILLIS_PER_SECOND = 1_000.0

/** Prometheus instruments for the database, all registered in one [registry]. */
internal class Metrics(
    registry: PrometheusRegistry,
) {
    private val statementsExecuted: Counter =
        Counter
            .builder()
            .name("db_statements_executed")
            .help("Number of SQL statements executed")
            .labelNames("operation")
            .register(registry)

    private val rowsReturned: Counter =
        Counter
            .builder()
            .name("db_rows_returned")
            .help("Number of rows returned to the caller")
            .register(registry)

    private val statementDuration: Histogram =
        Histogram
            .builder()
            .name("db_statement_duration_seconds")
            .help("Duration of SQL statement execution")
            .labelNames("operation")
            .register(registry)

    fun recordStatement(operation: String) {
        statementsExecuted.labelValues(operation).inc()
    }

    fun recordStatementDuration(
        operation: String,
        millis: Long,
    ) {
        statementDuration.labelValues(operation).observe(millis / MILLIS_PER_SECOND)
    }

    fun recordRow() {
        rowsReturned.inc()
    }
}
