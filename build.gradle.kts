import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.HttpURLConnection
import java.net.URI

plugins {
    kotlin("jvm") version "2.5.0"
    application
}

group = "me.zdziszkee"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("io.prometheus:prometheus-metrics-core:1.10.0")
    implementation("io.prometheus:prometheus-metrics-exporter-httpserver:1.10.0")
    implementation("io.prometheus:prometheus-metrics-instrumentation-jvm:1.10.0")
    implementation("com.github.loki4j:loki-logback-appender:2.1.1")
    implementation("ch.qos.logback:logback-classic:1.6.8")
    implementation("org.slf4j:slf4j-api:2.0.20")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.8.0")

    testImplementation("io.kotest:kotest-runner-junit5:6.2.7")
    testImplementation("io.kotest:kotest-assertions-core:6.2.7")
    // ObservabilitySpec spins up throwaway Loki/Prometheus/Grafana containers.
    testImplementation("org.testcontainers:testcontainers:1.21.4")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("me.zdziszkee.database.MainKt")
}

sourceSets {
    main {
        kotlin.setSrcDirs(listOf("src"))
        resources.setSrcDirs(listOf("resources"))
    }
    test {
        kotlin.setSrcDirs(listOf("test/src"))
        resources.setSrcDirs(listOf("test/resources"))
    }
}

// Deploys the observability stack as fixed-name Podman containers on the usual
// ports (Grafana 3001, Prometheus 9090, Loki 3100), removing any previous
// incarnation first so every test run starts clean. Containers are left running
// afterwards ("always on"); ObservabilitySpec uses them when present and falls
// back to ephemeral Testcontainers where Podman is absent (CI/Docker).
val podmanPath =
    (
        (System.getenv("PATH") ?: "").split(File.pathSeparator).map { File(it, "podman") } +
            listOf(File("/usr/bin/podman"), File("/bin/podman"))
    ).firstOrNull { it.canExecute() }
        ?.absolutePath

abstract class RedeployObservabilityStack : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val podmanExecutable: Property<String>

    @get:InputDirectory
    abstract val observabilityDirectory: DirectoryProperty

    @TaskAction
    fun redeploy() {
        val podman = podmanExecutable.orNull
        if (podman == null) {
            logger.lifecycle("podman not found; skipping observability redeploy (spec will use Testcontainers)")
            return
        }

        fun run(vararg arguments: String): Int = ProcessBuilder(podman, *arguments).inheritIO().start().waitFor()

        fun runOrFail(vararg arguments: String) {
            val exit = run(*arguments)
            check(exit == 0) { "podman ${arguments.joinToString(" ")} exited $exit" }
        }

        if (run("network", "exists", "database") != 0) runOrFail("network", "create", "database")
        // -v also removes anonymous volumes (image-declared data dirs), so no
        // logs or metrics survive into the next run; data dirs are tmpfs anyway.
        listOf("database-grafana", "database-loki", "database-prometheus").forEach { run("rm", "-fv", it) }
        val observability = observabilityDirectory.get().asFile.absolutePath
        runOrFail(
            "run",
            "-d",
            "--name",
            "database-loki",
            "--network",
            "database",
            "--network-alias",
            "database-loki",
            "-p",
            "3100:3100",
            "--mount",
            "type=tmpfs,target=/loki,tmpfs-mode=1777",
            "-v",
            "$observability/loki/loki-config.yml:/etc/loki/local-config.yaml:ro",
            "grafana/loki:latest",
        )
        runOrFail(
            "run",
            "-d",
            "--name",
            "database-prometheus",
            "--network",
            "database",
            "--network-alias",
            "database-prometheus",
            "-p",
            "9090:9090",
            "--mount",
            "type=tmpfs,target=/prometheus,tmpfs-mode=1777",
            "-v",
            "$observability/prometheus/prometheus.yml:/etc/prometheus/prometheus.yml:ro",
            "prom/prometheus:latest",
        )
        runOrFail(
            "run",
            "-d",
            "--name",
            "database-grafana",
            "--network",
            "database",
            "--network-alias",
            "database-grafana",
            "-p",
            "3001:3000",
            "--mount",
            "type=tmpfs,target=/var/lib/grafana,tmpfs-mode=1777",
            "-e",
            "GF_SECURITY_ADMIN_PASSWORD=admin",
            "-v",
            "$observability/grafana/provisioning:/etc/grafana/provisioning:ro",
            "-v",
            "$observability/grafana/dashboards:/var/lib/grafana/dashboards:ro",
            "grafana/grafana:latest",
        )
        val health =
            listOf(
                "http://localhost:3100/ready",
                "http://localhost:9090/-/healthy",
                "http://localhost:3001/api/health",
            )
        val deadline = System.currentTimeMillis() + 120_000
        var up = false
        while (!up && System.currentTimeMillis() < deadline) {
            up =
                health.all { url ->
                    try {
                        (URI.create(url).toURL().openConnection() as HttpURLConnection).run {
                            connectTimeout = 2_000
                            readTimeout = 2_000
                            responseCode == 200
                        }
                    } catch (exception: Exception) {
                        false
                    }
                }
            if (!up) Thread.sleep(1_000)
        }
        check(up) { "Observability stack did not become healthy within 120s: $health" }
        logger.lifecycle(
            "Observability stack redeployed: Grafana http://localhost:3001, " +
                "Prometheus http://localhost:9090, Loki http://localhost:3100",
        )
    }
}

val redeployObservabilityStack =
    tasks.register<RedeployObservabilityStack>("redeployObservabilityStack") {
        group = "verification"
        description = "Removes and redeploys the fixed-port observability containers (Podman)."
        outputs.upToDateWhen { false }
        podmanExecutable.set(podmanPath)
        observabilityDirectory.set(layout.projectDirectory.dir("observability"))
    }

tasks.test {
    dependsOn(redeployObservabilityStack)
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
    }
    // An external SQLLogicTest corpus drives the gated LogicTestSpec case: either a
    // local slt/ directory or the SQLLOGICTEST_DIR environment variable.
    inputs.files(fileTree("slt")).withPropertyName("sltCorpus").optional()
    inputs.property("sqllogictestDir", System.getenv("SQLLOGICTEST_DIR") ?: "")

    // ObservabilitySpec uses Testcontainers. Point it at the rootless Podman socket
    // when one exists and DOCKER_HOST is unset (systemctl --user enable --now
    // podman.socket); Ryuk cannot manage rootless Podman containers, and the spec
    // stops its containers explicitly, so it is disabled.
    val podmanSocket =
        providers
            .environmentVariable("XDG_RUNTIME_DIR")
            .orNull
            ?.let { file("$it/podman/podman.sock") }
    if (podmanSocket?.exists() == true && providers.environmentVariable("DOCKER_HOST").orNull.isNullOrBlank()) {
        environment("DOCKER_HOST", "unix://${podmanSocket.absolutePath}")
    }
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
    systemProperty("testcontainers.ryuk.disabled", "true")

    // With Podman present the redeploy task has just brought the fixed stack up
    // healthy on :3100, so select Loki shipping for the whole test JVM: every
    // spec's per-statement logs land in app=database-test, not just
    // ObservabilitySpec's. Without Podman the console-only test config stays
    // and the spec reconfigures Logback itself for its ephemeral containers.
    if (podmanPath != null) {
        systemProperty(
            "logback.configurationFile",
            file("test/resources/logback-loki-test.xml").absolutePath,
        )
    }
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

// The ktlint and detekt engines touch sun.misc.Unsafe, which JDK 24+ reports as
// terminally deprecated. Allow it explicitly instead of printing warnings.
fun JavaExec.allowUnsafeAccessOnModernJdks() {
    if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_24)) {
        jvmArgs("--sun-misc-unsafe-memory-access=allow")
    }
}

val ktlintCli = configurations.create("ktlintCli")

dependencies {
    ktlintCli("io.github.ktlint.core:ktlint-cli:2.0.0")
}

val ktlintCheck =
    tasks.register<JavaExec>("ktlintCheck") {
        group = "verification"
        description = "Checks Kotlin code style with ktlint."
        classpath = ktlintCli
        mainClass.set("io.github.ktlint.core.Main")
        allowUnsafeAccessOnModernJdks()
        args(
            "src/**/*.kt",
            "test/src/**/*.kt",
            "build.gradle.kts",
            "settings.gradle.kts",
        )
    }

val ktlintFormat =
    tasks.register<JavaExec>("ktlintFormat") {
        group = "formatting"
        description = "Formats Kotlin code with ktlint."
        classpath = ktlintCli
        mainClass.set("io.github.ktlint.core.Main")
        allowUnsafeAccessOnModernJdks()
        args(
            "--format",
            "src/**/*.kt",
            "test/src/**/*.kt",
            "build.gradle.kts",
            "settings.gradle.kts",
        )
    }

val detektCli = configurations.create("detektCli")

dependencies {
    detektCli("dev.detekt:detekt-cli:2.0.0-alpha.8")
}

val detekt =
    tasks.register<JavaExec>("detekt") {
        group = "verification"
        description = "Runs detekt static analysis."
        classpath = detektCli
        mainClass.set("dev.detekt.cli.Main")
        args(
            "--all-rules",
            "--config",
            "detekt-config.yml",
            "--excludes",
            "**/build/**",
            "--fail-on-severity",
            "Info",
            "--input",
            "src",
            "--input",
            "test/src",
        )
        allowUnsafeAccessOnModernJdks()
    }

tasks.check {
    dependsOn(ktlintCheck, detekt)
}
