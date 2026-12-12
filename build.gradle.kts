import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

tasks.test {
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
