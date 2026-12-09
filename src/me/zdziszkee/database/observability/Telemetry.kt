package me.zdziszkee.database.observability

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.LongCounter
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanBuilder
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk

/**
 * Entry point for traces, metrics and logs.
 *
 * Traces and metrics are recorded through the OpenTelemetry API; logs are bridged from
 * SLF4J/Logback by the OpenTelemetry Logback appender configured in `logback.xml`.
 * The SDK is configured from the standard `OTEL_*` environment variables through
 * `opentelemetry-sdk-extension-autoconfigure`, so exporting to any OTLP backend
 * (the Grafana LGTM stack by default) needs no code changes.
 */
class Telemetry(
    val openTelemetry: OpenTelemetry,
    private val closeable: AutoCloseable? = null,
) : AutoCloseable {
    private val tracer: Tracer = openTelemetry.getTracer(INSTRUMENTATION_NAME, INSTRUMENTATION_VERSION)
    private val meter: Meter = openTelemetry.getMeter(INSTRUMENTATION_NAME)

    private val statementsExecuted: LongCounter =
        meter
            .counterBuilder("db.statements.executed")
            .setDescription("Number of SQL statements executed")
            .setUnit("{statement}")
            .build()

    private val rowsReturned: LongCounter =
        meter
            .counterBuilder("db.rows.returned")
            .setDescription("Number of rows returned to the caller")
            .setUnit("{row}")
            .build()

    /**
     * Runs [block] inside a new span, recording exceptions and error status on failure.
     */
    @Suppress("TooGenericExceptionCaught") // Every failure, including Errors, must be recorded and rethrown.
    fun <T> span(
        name: String,
        configure: SpanBuilder.() -> Unit = {},
        block: () -> T,
    ): T {
        val span: Span = tracer.spanBuilder(name).apply(configure).startSpan()
        return span.makeCurrent().use {
            try {
                block().also { span.setStatus(StatusCode.OK) }
            } catch (error: Throwable) {
                span.setStatus(StatusCode.ERROR, error.message ?: error::class.simpleName ?: "error")
                span.recordException(error)
                throw error
            } finally {
                span.end()
            }
        }
    }

    fun recordStatement(kind: String) {
        statementsExecuted.add(1, Attributes.of(OPERATION_KEY, kind))
    }

    fun recordRow() {
        rowsReturned.add(1)
    }

    override fun close() {
        closeable?.close()
    }

    companion object {
        private const val INSTRUMENTATION_NAME = "me.zdziszkee.database"
        private const val INSTRUMENTATION_VERSION = "1.0.0"
        private const val SERVICE_NAME = "subq-database"
        private val OPERATION_KEY: AttributeKey<String> = AttributeKey.stringKey("db.operation.name")

        /**
         * Builds the SDK from the `OTEL_*` environment variables. With no configuration,
         * OTLP/gRPC is sent to `http://localhost:4317`, which is where the LGTM stack listens.
         */
        fun fromEnvironment(): Telemetry {
            val configured =
                AutoConfiguredOpenTelemetrySdk
                    .builder()
                    .addPropertiesSupplier { mapOf("otel.service.name" to SERVICE_NAME) }
                    .build()
            return Telemetry(configured.openTelemetrySdk, configured.openTelemetrySdk)
        }

        /** No-op telemetry, used when the caller does not wire up observability. */
        fun disabled(): Telemetry = Telemetry(OpenTelemetry.noop())
    }
}
