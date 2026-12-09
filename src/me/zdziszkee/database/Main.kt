package me.zdziszkee.database

import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import io.opentelemetry.instrumentation.runtimetelemetry.RuntimeTelemetry
import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.sql.SqlException
import me.zdziszkee.database.telemetry.Telemetry
import org.slf4j.LoggerFactory

private val EXIT_COMMANDS = setOf("exit", "quit", "\\q")

fun main() {
    val telemetry = Telemetry.fromEnvironment()
    OpenTelemetryAppender.install(telemetry.openTelemetry)
    val runtimeTelemetry = RuntimeTelemetry.create(telemetry.openTelemetry)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            runtimeTelemetry.close()
            telemetry.close()
        },
    )
    Repl(Database(telemetry)).run()
}

private class Repl(
    private val database: Database,
) {
    private val logger = LoggerFactory.getLogger(Repl::class.java)
    private val buffer = StringBuilder()

    fun run() {
        logger.info("Starting database REPL")
        while (true) {
            val line = readCommand() ?: break
            buffer.appendLine(line)
            if (line.trim().endsWith(";")) {
                try {
                    database.execute(buffer.toString()).forEach(::printResult)
                } catch (e: SqlException) {
                    logger.error("SQL error", e)
                    println("ERROR: ${e.message}")
                }
                buffer.setLength(0)
            }
        }
        logger.info("Database REPL stopped")
    }

    private fun readCommand(): String? {
        print(if (buffer.isEmpty()) "db> " else " ...> ")
        System.out.flush()
        val line = readlnOrNull() ?: return null
        if (buffer.isEmpty() && line.trim().lowercase() in EXIT_COMMANDS) return null
        return line
    }

    private fun printResult(result: Query) {
        when (result) {
            is Command -> {
                println(result.message)
            }

            is Rows -> {
                println(result.columns.joinToString(" | "))
                result.forEach { row -> println(row.values.joinToString(" | ")) }
            }
        }
    }
}
