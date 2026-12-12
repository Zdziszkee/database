package me.zdziszkee.database.sqllogictest

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.prometheus.metrics.model.registry.PrometheusRegistry
import me.zdziszkee.database.api.Database
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private fun resource(name: String): String {
    val path = "sqllogictest/$name"
    val stream =
        checkNotNull(LogicTestSpec::class.java.classLoader.getResourceAsStream(path)) {
            "Missing sqllogictest fixture: $path"
        }
    return stream.use { it.readBytes().toString(Charsets.UTF_8) }
}

private fun metricsUnavailable(exception: Exception): AutoCloseable? {
    println("Metrics endpoint unavailable (is a REPL already running?): ${exception.message}")
    return null
}

private fun corpusDirectory(): Path? {
    val configured = System.getenv("SQLLOGICTEST_DIR")?.takeIf { it.isNotBlank() }
    if (configured != null) return Path.of(configured)
    val local = Path.of("slt")
    if (Files.isDirectory(local)) return local
    return LogicTestSpec::class.java.classLoader
        .getResource("sqllogictest/corpus")
        ?.let { Path.of(it.toURI()) }
}

class LogicTestSpec :
    FunSpec({
        val registry = PrometheusRegistry()
        var metrics: AutoCloseable? = null

        beforeSpec {
            metrics =
                try {
                    Database(registry).startMetrics()
                } catch (exception: IOException) {
                    // startMetrics sneaky-throws BindException (an IOException) when a REPL holds :9464.
                    metricsUnavailable(exception)
                } catch (exception: RuntimeException) {
                    metricsUnavailable(exception)
                }
        }

        afterSpec {
            metrics?.close()
        }

        test("parses comments, conditionals, sort modes, labels and EOF-terminated records") {
            val records = Parser(resource("edges.sql")).parse()

            records.size shouldBe 3
            val query = records[0].shouldBeInstanceOf<Record.Query>()
            query.conditions shouldBe listOf(Condition("sqlite", skip = false), Condition("mysql", skip = true))
            query.types shouldBe "I"
            query.sort shouldBe SortMode.NOSORT
            query.label shouldBe null
            query.hashThreshold shouldBe 0
            query.expected shouldBe listOf("7")

            val statement = records[1].shouldBeInstanceOf<Record.Statement>()
            statement.expectError shouldBe true
            statement.sql shouldBe "INSERT INTO t VALUES (1)"

            val labelled = records[2].shouldBeInstanceOf<Record.Query>()
            labelled.sort shouldBe SortMode.VALUESORT
            labelled.label shouldBe "mylabel"
            labelled.expected shouldBe listOf("1", "x")
        }

        test("runs the pilot corpus and categorizes every outcome") {
            val report = Runner().run(resource("pilot.sql"), "pilot.sql")

            report.files shouldBe 1
            report.passed shouldBe 12
            report.skipped shouldBe 3
            report.unsupported shouldBe 1
            report.wrongResult shouldBe 0
            report.executionError shouldBe 1
            report.errorMismatch shouldBe 1
            report.total shouldBe 18
            report.samples.map(FailureEntry::category) shouldBe
                listOf(Category.UNSUPPORTED, Category.ERROR_MISMATCH, Category.EXECUTION_ERROR)
        }

        test("runs the vendored SQLLogicTest evidence subset") {
            val directory =
                Path.of(
                    checkNotNull(LogicTestSpec::class.java.classLoader.getResource("sqllogictest/evidence")) {
                        "Missing vendored evidence subset"
                    }.toURI(),
                )
            val report = Runner(registry = registry).runDirectory(directory)

            report.files shouldBe 12
            report.passed shouldBe 324
            report.skipped shouldBe 104
            report.unsupported shouldBe 0
            report.wrongResult shouldBe 0
            report.executionError shouldBe 0
            report.errorMismatch shouldBe 0
            report.total shouldBe 428
        }

        test("runs an external corpus when one is available") {
            val directory = corpusDirectory()
            if (directory != null) {
                val report = Runner(registry = registry).runDirectory(directory)
                val summary = report.summary()
                println(summary)
                System.getenv("SQLLOGICTEST_REPORT")?.takeIf { it.isNotBlank() }?.let { location ->
                    val path = Path.of(location)
                    path.parent?.createDirectories()
                    path.writeText(summary)
                }

                (report.files > 0) shouldBe true
                (report.total > 0) shouldBe true
            }
        }
    })
