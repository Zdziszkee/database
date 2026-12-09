package me.zdziszkee.database

import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.QueryResult
import me.zdziszkee.database.observability.Telemetry
import me.zdziszkee.database.sql.SqlException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private val logger: Logger = LoggerFactory.getLogger("me.zdziszkee.database.Main")
private val EXIT_COMMANDS = setOf("exit", "quit", "\\q")

fun main() {
    val telemetry = Telemetry.fromEnvironment()
    OpenTelemetryAppender.install(telemetry.openTelemetry)
    Runtime.getRuntime().addShutdownHook(Thread { telemetry.close() })
    logger.info("Starting database REPL")

    val database = Database(telemetry)
    val buffer = StringBuilder()
    while (true) {
        val line = readCommand(buffer) ?: break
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

private fun readCommand(buffer: StringBuilder): String? {
    print(if (buffer.isEmpty()) "db> " else " ...> ")
    System.out.flush()
    val line = readlnOrNull() ?: return null
    if (buffer.isEmpty() && line.trim().lowercase() in EXIT_COMMANDS) return null
    return line
}

private fun printResult(result: QueryResult) {
    when (result) {
        is QueryResult.Command -> {
            println(result.message)
        }

        is QueryResult.Rows -> {
            println(result.columns.joinToString(" | "))
            result.rows.forEach { row -> println(row.values.joinToString(" | ")) }
        }
    }
}
