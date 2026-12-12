package me.zdziszkee.database.api

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.joran.JoranConfigurator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.prometheus.metrics.exporter.httpserver.HTTPServer
import io.prometheus.metrics.model.registry.PrometheusRegistry
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.load
import org.slf4j.LoggerFactory
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.MountableFile
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

private const val LOKI_URL = "LOKI_URL"
private const val LOKI_PORT = 3100
private const val PROMETHEUS_PORT = 9090
private const val GRAFANA_PORT = 3000
private const val SCRAPE_PORT = 9464
private const val STARTUP_SECONDS = 120L
private const val POLL_MILLIS = 500L
private const val FIXED_GRAFANA_URL = "http://localhost:3001"
private const val FIXED_PROMETHEUS_URL = "http://localhost:9090"
private const val FIXED_LOKI_URL = "http://localhost:3100"

private val client: HttpClient =
    HttpClient.newBuilder().connectTimeout(JavaDuration.ofSeconds(2)).build()

// Stack tests run against the fixed-port deployment the Gradle test task
// redeploys on every run when Podman is present; failing that, whenever a
// container runtime is reachable (Docker, or Podman via the DOCKER_HOST the
// Gradle test task sets) the spec spins up ephemeral Testcontainers itself.
// With neither, the stack tests are disabled and the suite needs nothing.
private val runtime: Boolean by lazy {
    try {
        DockerClientFactory.instance().isDockerAvailable()
    } catch (exception: RuntimeException) {
        println("Container runtime unavailable: ${exception.message}")
        false
    }
}

private val deployed: Boolean by lazy { fixedStackUp() }

private fun fixedStackUp(): Boolean =
    try {
        fetch("$FIXED_LOKI_URL/ready").statusCode() == 200 &&
            fetch("$FIXED_PROMETHEUS_URL/-/healthy").statusCode() == 200 &&
            fetch("$FIXED_GRAFANA_URL/api/health").statusCode() == 200
    } catch (exception: IOException) {
        false
    }

private fun stackEnabled(): Boolean = deployed || runtime

private fun fetch(
    url: String,
    authorization: String? = null,
): HttpResponse<String> {
    val builder =
        HttpRequest
            .newBuilder(URI.create(url))
            .timeout(JavaDuration.ofSeconds(5))
            .GET()
    if (authorization != null) builder.header("Authorization", authorization)
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
}

private fun basicAuth(credentials: String): String =
    "Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray(StandardCharsets.UTF_8))

private fun await(
    timeout: JavaDuration,
    probe: () -> Boolean,
): Boolean {
    val deadline = System.nanoTime() + timeout.toNanos()
    while (System.nanoTime() < deadline) {
        if (probe()) return true
        Thread.sleep(POLL_MILLIS)
    }
    return probe()
}

private fun unavailable(exception: Exception): HTTPServer? {
    println("Metrics port $SCRAPE_PORT unavailable (is a REPL already running?): ${exception.message}")
    return null
}

private fun Query.rowCount(): Int = shouldBeInstanceOf<Rows>().asSequence().count()

private fun projectFile(relative: String): Path {
    var directory: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
    while (directory != null) {
        val candidate = directory.resolve(relative)
        if (Files.exists(candidate)) return candidate
        directory = directory.parent
    }
    error("Cannot locate $relative from ${System.getProperty("user.dir")}")
}

private fun endpoint(
    container: GenericContainer<*>,
    port: Int,
): String = "http://localhost:${container.getMappedPort(port)}"

private fun configureLogging(name: String) {
    val context =
        checkNotNull(LoggerFactory.getILoggerFactory() as? LoggerContext) { "Logback is not the active SLF4J provider" }
    context.reset()
    val configurator = JoranConfigurator()
    configurator.context = context
    val url =
        checkNotNull(ObservabilitySpec::class.java.classLoader.getResource(name)) { "Missing test logback config: $name" }
    configurator.doConfigure(url)
}

private fun lokiContainer(network: Network): GenericContainer<*> =
    GenericContainer("grafana/loki:latest")
        .withNetwork(network)
        .withNetworkAliases("database-loki")
        .withCopyFileToContainer(
            MountableFile.forHostPath(projectFile("observability/loki/loki-config.yml")),
            "/etc/loki/local-config.yaml",
        ).withExposedPorts(LOKI_PORT)
        .waitingFor(Wait.forHttp("/ready").forPort(LOKI_PORT).forStatusCode(200))
        .withStartupTimeout(JavaDuration.ofSeconds(STARTUP_SECONDS))

private fun prometheusContainer(network: Network): GenericContainer<*> =
    GenericContainer("prom/prometheus:latest")
        .withNetwork(network)
        .withNetworkAliases("database-prometheus")
        .withCopyFileToContainer(
            MountableFile.forHostPath(projectFile("observability/prometheus/prometheus.yml")),
            "/etc/prometheus/prometheus.yml",
        ).withExposedPorts(PROMETHEUS_PORT)
        .waitingFor(Wait.forHttp("/-/healthy").forPort(PROMETHEUS_PORT).forStatusCode(200))
        .withStartupTimeout(JavaDuration.ofSeconds(STARTUP_SECONDS))

private fun grafanaContainer(network: Network): GenericContainer<*> =
    GenericContainer("grafana/grafana:latest")
        .withNetwork(network)
        .withNetworkAliases("database-grafana")
        .withEnv("GF_SECURITY_ADMIN_PASSWORD", "admin")
        .withCopyFileToContainer(
            MountableFile.forHostPath(projectFile("observability/grafana/provisioning")),
            "/etc/grafana/provisioning",
        ).withCopyFileToContainer(
            MountableFile.forHostPath(projectFile("observability/grafana/dashboards")),
            "/var/lib/grafana/dashboards",
        ).withExposedPorts(GRAFANA_PORT)
        .waitingFor(Wait.forHttp("/api/health").forPort(GRAFANA_PORT).forStatusCode(200))
        .withStartupTimeout(JavaDuration.ofSeconds(STARTUP_SECONDS))

class ObservabilitySpec :
    FunSpec({
        var network: Network? = null
        var loki: GenericContainer<*>? = null
        var prometheus: GenericContainer<*>? = null
        var grafana: GenericContainer<*>? = null
        var grafanaUrl: String? = null
        var prometheusUrl: String? = null
        var lokiUrl: String? = null

        beforeSpec {
            if (!stackEnabled()) {
                println("No observability stack available; containers not started")
                return@beforeSpec
            }
            if (deployed) {
                grafanaUrl = FIXED_GRAFANA_URL
                prometheusUrl = FIXED_PROMETHEUS_URL
                lokiUrl = FIXED_LOKI_URL
                println("Using deployed observability stack: Grafana $grafanaUrl, Prometheus $prometheusUrl, Loki $lokiUrl")
            } else {
                // One shared network with the aliases the Grafana provisioning expects
                // (database-loki / database-prometheus), replacing the old quadlet network.
                network = Network.newNetwork()
                loki = lokiContainer(checkNotNull(network))
                checkNotNull(loki).start()
                prometheus = prometheusContainer(checkNotNull(network))
                checkNotNull(prometheus).start()
                grafana = grafanaContainer(checkNotNull(network))
                checkNotNull(grafana).start()
                grafanaUrl = endpoint(checkNotNull(grafana), GRAFANA_PORT)
                prometheusUrl = endpoint(checkNotNull(prometheus), PROMETHEUS_PORT)
                lokiUrl = endpoint(checkNotNull(loki), LOKI_PORT)
                println("Grafana (test container, removed after this spec): $grafanaUrl")
                println("Prometheus: $prometheusUrl, Loki: $lokiUrl")
            }
            System.setProperty(LOKI_URL, "${checkNotNull(lokiUrl)}/loki/api/v1/push")
            configureLogging("logback-loki-test.xml")
        }

        afterSpec {
            if (stackEnabled()) {
                // Deployed mode: keep shipping for any specs after this one (the
                // Gradle-selected default). Ephemeral mode: back to console-only.
                configureLogging(if (deployed) "logback-loki-test.xml" else "logback-test.xml")
                System.clearProperty(LOKI_URL)
            }
            listOf(loki, prometheus, grafana).forEach { container ->
                try {
                    container?.stop()
                } catch (exception: RuntimeException) {
                    println("Stopping observability container failed: ${exception.message}")
                }
            }
            try {
                network?.close()
            } catch (exception: RuntimeException) {
                println("Closing observability network failed: ${exception.message}")
            }
        }

        test("serves db metrics over HTTP") {
            val database = Database(PrometheusRegistry())
            // Port 0 asks the OS for a free ephemeral port.
            database.startMetrics(0).use { server ->
                val script = load("observability/serves-db-metrics-over-http.sql")
                database.execute(script["create"])
                database.execute(script["insert"])
                database.execute(script["select"]).single().rowCount() shouldBe 2
                shouldThrow<Failure> { database.execute(script["invalid"]) }

                val body = fetch("http://127.0.0.1:${server.port}/metrics").body()
                body shouldContain """db_statements_executed_total{operation="create_table",status="success"} 1.0"""
                body shouldContain """db_statements_executed_total{operation="insert",status="success"} 1.0"""
                body shouldContain """db_statements_executed_total{operation="select",status="success"} 1.0"""
                body shouldContain "db_parse_errors_total 1.0"
                body shouldContain "db_rows_inserted_total 2.0"
                body shouldContain """db_rows_affected_total{operation="insert"} 2.0"""
                body shouldContain """db_statement_duration_seconds_bucket{operation="create_table",status="success",le="0.001"}"""
                body shouldContain """db_rows_returned_total{operation="select"} 2.0"""
                body shouldContain "db_tables 1.0"
                body shouldContain "jvm_memory_used_bytes"
            }
        }

        test("finds healthy Prometheus, Grafana and Loki endpoints").config(enabledIf = { stackEnabled() }) {
            val prometheusUrl = checkNotNull(prometheusUrl)
            val grafanaUrl = checkNotNull(grafanaUrl)
            val lokiUrl = checkNotNull(lokiUrl)

            val healthy = fetch("$prometheusUrl/-/healthy")
            healthy.statusCode() shouldBe 200
            healthy.body() shouldContain "Healthy"

            val grafanaHealthy = fetch("$grafanaUrl/api/health")
            grafanaHealthy.statusCode() shouldBe 200
            grafanaHealthy.body() shouldContain Regex("\"database\"\\s*:\\s*\"ok\"")

            val lokiReady = fetch("$lokiUrl/ready")
            lokiReady.statusCode() shouldBe 200

            // Through Grafana itself: proves the provisioned datasources resolve
            // on the shared container network (database-loki / database-prometheus).
            val grafanaAuth = basicAuth("admin:admin")
            val lokiDatasource = fetch("$grafanaUrl/api/datasources/uid/loki/health", grafanaAuth)
            lokiDatasource.statusCode() shouldBe 200
            val prometheusDatasource = fetch("$grafanaUrl/api/datasources/uid/prometheus/health", grafanaAuth)
            prometheusDatasource.statusCode() shouldBe 200
        }

        test("ships statement logs to Loki").config(enabledIf = { stackEnabled() }, timeout = 60.seconds) {
            val lokiUrl = checkNotNull(lokiUrl)
            val database = Database()
            val script = load("observability/ships-statement-logs-to-loki.sql")
            database.execute(script["create"])
            database.execute(script["insert"])
            database.execute(script["select"]).single().rowCount() shouldBe 1

            val marker = "Executing insert statement"
            val expression = URLEncoder.encode("{app=\"database-test\"} |= \"$marker\"", StandardCharsets.UTF_8)
            var seen: HttpResponse<String>? = null
            val found =
                await(JavaDuration.ofSeconds(30)) {
                    try {
                        val response = fetch("$lokiUrl/loki/api/v1/query_range?query=$expression&limit=10")
                        seen = response
                        response.statusCode() == 200 && response.body().contains(marker)
                    } catch (exception: IOException) {
                        println("Loki query failed: ${exception.message}")
                        false
                    }
                }
            require(found) {
                "No '$marker' line arrived in the Loki test container stream app=database-test within 30s. " +
                    "Last response: ${seen?.statusCode()} ${seen?.body()}"
            }
            checkNotNull(seen?.body()) { "Loki query produced no response" } shouldContain "\"app\":\"database-test\""
        }

        test("exposes db metrics to Prometheus scraping").config(enabledIf = { stackEnabled() }, timeout = 90.seconds) {
            val prometheusUrl = checkNotNull(prometheusUrl)
            val database = Database(PrometheusRegistry())
            val server =
                try {
                    database.startMetrics(SCRAPE_PORT)
                } catch (exception: IOException) {
                    // startMetrics sneaky-throws BindException (an IOException) when a REPL holds :9464.
                    unavailable(exception)
                } catch (exception: RuntimeException) {
                    unavailable(exception)
                }
            try {
                if (server != null) {
                    database.execute(load("observability/exposes-db-metrics-to-prometheus-scraping.sql")["create"])
                    val expression =
                        URLEncoder.encode(
                            """db_statements_executed_total{operation="create_table",status="success"}""",
                            StandardCharsets.UTF_8,
                        )
                    val found =
                        await(JavaDuration.ofSeconds(45)) {
                            try {
                                val body = fetch("$prometheusUrl/api/v1/query?query=$expression").body()
                                body.contains("\"operation\":\"create_table\"")
                            } catch (exception: IOException) {
                                println("Prometheus query failed: ${exception.message}")
                                false
                            }
                        }
                    require(found) {
                        "Prometheus container did not scrape db_statements_executed_total{operation=\"create_table\"} " +
                            "from :$SCRAPE_PORT within 45s; is the database target up?"
                    }
                } else {
                    val targets = fetch("$prometheusUrl/api/v1/targets").body()
                    targets shouldContain "\"health\":\"up\""
                }
            } finally {
                server?.close()
            }
        }
    })
