package me.zdziszkee.database.api

import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Gauge
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.model.registry.PrometheusRegistry

private const val MILLIS_PER_SECOND = 1_000.0
private const val OPERATION_LABEL = "operation"
private const val STATUS_SUCCESS = "success"
private const val STATUS_ERROR = "error"

/** Prometheus instruments for the database, all registered in one [registry]. */
internal class Metrics(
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

    fun recordStatement(
        operation: String,
        succeeded: Boolean,
    ) {
        statementsExecuted.labelValues(operation, if (succeeded) STATUS_SUCCESS else STATUS_ERROR).inc()
    }

    fun recordParseError() {
        parseErrors.inc()
    }

    fun recordStatementDuration(
        operation: String,
        millis: Long,
    ) {
        statementDuration.labelValues(operation).observe(millis / MILLIS_PER_SECOND)
    }

    fun recordRow(operation: String) {
        rowsReturned.labelValues(operation).inc()
    }

    fun recordInsertedRows(count: Int) {
        if (count > 0) rowsInserted.inc(count.toDouble())
    }

    fun recordTables(count: Int) {
        tables.set(count.toDouble())
    }
}
