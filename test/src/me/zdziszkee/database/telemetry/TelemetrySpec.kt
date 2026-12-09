package me.zdziszkee.database.telemetry

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.data.MetricData
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.sql.SqlException

private class TestTelemetry {
    val spanExporter: InMemorySpanExporter = InMemorySpanExporter.create()
    val metricReader: InMemoryMetricReader = InMemoryMetricReader.create()
    val telemetry: Telemetry

    init {
        val tracerProvider =
            SdkTracerProvider
                .builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build()
        val meterProvider =
            SdkMeterProvider
                .builder()
                .registerMetricReader(metricReader)
                .build()
        val sdk =
            OpenTelemetrySdk
                .builder()
                .setTracerProvider(tracerProvider)
                .setMeterProvider(meterProvider)
                .build()
        telemetry = Telemetry(sdk)
    }
}

private fun InMemoryMetricReader.counter(name: String): MetricData? = collectAllMetrics().firstOrNull { it.name == name }

private fun MetricData.sum(): Long = longSumData.points.sumOf { it.value }

class TelemetrySpec :
    FunSpec({
        test("records a span for the execution, one per statement and one per engine operator") {
            val test = TestTelemetry()
            val database = Database(test.telemetry)

            val results = database.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1); SELECT * FROM t;")
            results.filterIsInstance<Rows>().forEach { it.asSequence().toList() }

            val spans = test.spanExporter.finishedSpanItems
            spans.map { it.name } shouldContainExactlyInAnyOrder
                listOf(
                    "db.create",
                    "db.statement.create_table",
                    "db.insert",
                    "db.statement.insert",
                    "db.scan",
                    "db.project",
                    "db.statement.select",
                    "db.execute",
                )
            spans.map { it.traceId }.toSet().size shouldBe 1
            spans.single { it.name == "db.execute" }.attributes.get(AttributeKey.stringKey("db.query.text")) shouldBe
                "CREATE TABLE t (id INT); INSERT INTO t VALUES (1); SELECT * FROM t;"
        }

        test("marks spans as error when execution fails") {
            val test = TestTelemetry()
            val database = Database(test.telemetry)

            shouldThrow<SqlException> { database.execute("SELECT * FROM missing;") }

            val spans = test.spanExporter.finishedSpanItems
            spans.map { it.name } shouldBe listOf("db.statement.select", "db.execute")
            spans.forEach { span ->
                span.status.statusCode shouldBe StatusCode.ERROR
                span.events.any { it.name == "exception" } shouldBe true
            }
        }

        test("counts executed statements and consumed rows") {
            val test = TestTelemetry()
            val database = Database(test.telemetry)

            database.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2);")
            val result = database.execute("SELECT * FROM t;").single().shouldBeInstanceOf<Rows>()
            result.asSequence().toList()

            test.metricReader.counter("db.statements.executed")?.sum() shouldBe 3
            test.metricReader.counter("db.rows.returned")?.sum() shouldBe 2
        }

        test("sets OK status on successful spans") {
            val test = TestTelemetry()

            test.telemetry.span("manual.span") { 42 } shouldBe 42

            val span = test.spanExporter.finishedSpanItems.single()
            span.status.statusCode shouldBe StatusCode.OK
        }

        test("disabled telemetry executes blocks normally") {
            Telemetry.disabled().span("noop") { "done" } shouldBe "done"
        }
    })
