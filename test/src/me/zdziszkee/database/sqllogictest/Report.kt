package me.zdziszkee.database.sqllogictest

internal enum class Category {
    UNSUPPORTED,
    WRONG_RESULT,
    EXECUTION_ERROR,
    ERROR_MISMATCH,
}

internal data class FailureEntry(
    val file: String,
    val line: Int,
    val category: Category,
    val detail: String,
)

internal data class Report(
    val files: Int,
    val passed: Int,
    val skipped: Int,
    val unsupported: Int,
    val wrongResult: Int,
    val executionError: Int,
    val errorMismatch: Int,
    val samples: List<FailureEntry>,
) {
    val total: Int
        get() = passed + skipped + unsupported + wrongResult + executionError + errorMismatch

    fun summary(): String =
        buildString {
            appendLine("sqllogictest pilot report")
            appendLine("files: $files")
            appendLine("total records: $total")
            appendLine("passed: $passed")
            appendLine("skipped: $skipped")
            appendLine("unsupported: $unsupported")
            appendLine("wrong result: $wrongResult")
            appendLine("execution error: $executionError")
            appendLine("error mismatch: $errorMismatch")
            appendLine("samples (${samples.size}):")
            samples.forEach { sample ->
                appendLine("- ${sample.file}:${sample.line} [${sample.category}] ${sample.detail}")
            }
        }
}

internal fun List<Report>.combined(samples: Int): Report =
    Report(
        files = sumOf(Report::files),
        passed = sumOf(Report::passed),
        skipped = sumOf(Report::skipped),
        unsupported = sumOf(Report::unsupported),
        wrongResult = sumOf(Report::wrongResult),
        executionError = sumOf(Report::executionError),
        errorMismatch = sumOf(Report::errorMismatch),
        samples = flatMap(Report::samples).take(samples),
    )
