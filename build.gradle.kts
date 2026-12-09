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
    implementation("io.opentelemetry:opentelemetry-api:1.68.0")
    implementation("io.opentelemetry:opentelemetry-sdk:1.68.0")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp:1.68.0")
    implementation("io.opentelemetry:opentelemetry-sdk-extension-autoconfigure:1.68.0")
    implementation("io.opentelemetry.semconv:opentelemetry-semconv:1.45.0")
    implementation("io.opentelemetry.instrumentation:opentelemetry-runtime-telemetry:2.34.0-alpha")
    implementation("io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0:2.34.0-alpha")
    implementation("ch.qos.logback:logback-classic:1.6.8")
    implementation("org.slf4j:slf4j-api:2.0.20")

    testImplementation("io.kotest:kotest-runner-junit5:6.2.7")
    testImplementation("io.kotest:kotest-assertions-core:6.2.7")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.68.0")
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
    }
}

tasks.test {
    useJUnitPlatform()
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
            "lsp-check/src/**/*.kt",
            "build.gradle.kts",
            "settings.gradle.kts",
            "lsp-check/build.gradle.kts",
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
            "lsp-check/src/**/*.kt",
            "build.gradle.kts",
            "settings.gradle.kts",
            "lsp-check/build.gradle.kts",
        )
    }

val detektCli = configurations.create("detektCli")

dependencies {
    detektCli("io.gitlab.arturbosch.detekt:detekt-cli:1.23.8")
}

val detekt =
    tasks.register<JavaExec>("detekt") {
        group = "verification"
        description = "Runs detekt static analysis."
        classpath = detektCli
        mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
        args(
            "--all-rules",
            "--config",
            "detekt-config.yml",
            "--excludes",
            "**/build/**",
            "--input",
            "src,test/src,lsp-check/src",
        )
        allowUnsafeAccessOnModernJdks()
    }

tasks.check {
    dependsOn(ktlintCheck, detekt)
}
