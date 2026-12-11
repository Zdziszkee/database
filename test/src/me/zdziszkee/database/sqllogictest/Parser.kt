package me.zdziszkee.database.sqllogictest

private const val DEFAULT_HASH_THRESHOLD = 8

internal class Parser(
    text: String,
) {
    private val lines: List<String> = text.lines()
    private var index: Int = 0
    private var hashThreshold: Int = DEFAULT_HASH_THRESHOLD
    private var rowWise: Boolean = false
    private val conditions: MutableList<Condition> = mutableListOf()
    private val records: MutableList<Record> = mutableListOf()

    fun parse(): List<Record> {
        while (index < lines.size) {
            val line = lines[index]
            val number = index + 1
            index++
            if (line.isComment() || line.isBlank()) continue
            dispatch(line, number)
        }
        return records
    }

    private fun dispatch(
        line: String,
        number: Int,
    ) {
        val tokens = tokens(line)
        when (tokens.firstOrNull()) {
            "skipif",
            "onlyif",
            -> addCondition(tokens, number)

            "halt" -> addHalt(number)

            "control" -> control(tokens, number)

            "hash-threshold" -> hashThreshold = threshold(tokens, number)

            "statement" -> records += statement(tokens, number)

            "query" -> records += query(tokens, number)

            else -> error("Unknown sqllogictest record '${tokens.firstOrNull()}' at line $number")
        }
    }

    private fun addCondition(
        tokens: List<String>,
        number: Int,
    ) {
        val engine =
            tokens.getOrNull(1)
                ?: error("Missing engine for '${tokens.first()}' at line $number")
        conditions += Condition(engine, skip = tokens.first() == "skipif")
    }

    private fun addHalt(number: Int) {
        records += Record.Halt(number, takeConditions())
    }

    private fun control(
        tokens: List<String>,
        number: Int,
    ) {
        val key = tokens.getOrNull(1)
        val value = tokens.getOrNull(2)
        if (key != "resultmode" || (value != "valuewise" && value != "rowwise")) {
            error("Unknown control record '${tokens.joinToString(" ")}' at line $number")
        }
        rowWise = value == "rowwise"
    }

    private fun threshold(
        tokens: List<String>,
        number: Int,
    ): Int {
        val value =
            tokens.getOrNull(1)?.toIntOrNull()
                ?: error("Missing hash threshold at line $number")
        require(value >= 0) { "Negative hash threshold at line $number" }
        return value
    }

    private fun statement(
        tokens: List<String>,
        number: Int,
    ): Record.Statement {
        val expectError =
            when (tokens.getOrNull(1)) {
                "ok" -> false
                "error" -> true
                else -> error("Statement at line $number must be 'ok' or 'error'")
            }
        val sql = collectSql()
        return Record.Statement(number, takeConditions(), expectError, sql, hasErrorPattern = expectError && tokens.size > 2)
    }

    private fun query(
        tokens: List<String>,
        number: Int,
    ): Record.Query {
        val types =
            tokens.getOrNull(1)
                ?: error("Missing query type string at line $number")
        val (sort, label) = sortAndLabel(tokens)
        val sql = mutableListOf<String>()
        val expected = mutableListOf<String>()
        collectQuery(sql, expected)
        val flatExpected = if (rowWise) expected.flatMap { it.split('\t') } else expected
        return Record.Query(number, takeConditions(), types, sort, label, hashThreshold, sql.joinToString("\n"), flatExpected, rowWise)
    }

    private fun sortAndLabel(tokens: List<String>): Pair<SortMode, String?> {
        var sort = SortMode.NOSORT
        var label: String? = null
        val third = tokens.getOrNull(2)
        val mode = third?.let { SortMode.entries.firstOrNull { candidate -> candidate.name.equals(it, ignoreCase = true) } }
        if (third != null && mode == null) label = third
        if (mode != null) sort = mode
        tokens.getOrNull(3)?.let { label = it }
        return sort to label
    }

    private fun collectQuery(
        sql: MutableList<String>,
        expected: MutableList<String>,
    ) {
        var results = false
        while (index < lines.size) {
            val line = lines[index]
            if (line.isComment()) {
                index++
                continue
            }
            if (!results && line.trim() == "----") {
                index++
                results = true
                continue
            }
            if (line.isBlank()) {
                index++
                return
            }
            if (results) expected += line else sql += line
            index++
        }
    }

    private fun collectSql(): String {
        val sql = mutableListOf<String>()
        while (index < lines.size) {
            val line = lines[index]
            if (line.isComment()) {
                index++
                continue
            }
            if (line.isBlank()) {
                index++
                break
            }
            sql += line
            index++
        }
        return sql.joinToString("\n")
    }

    private fun takeConditions(): List<Condition> {
        val taken = conditions.toList()
        conditions.clear()
        return taken
    }

    private fun tokens(line: String): List<String> = line.substringBefore('#').split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun String.isComment(): Boolean = trimStart().startsWith("#")
}
