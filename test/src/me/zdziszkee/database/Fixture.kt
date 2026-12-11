package me.zdziszkee.database

private val SECTION_MARKER = Regex("""^--\s*@([A-Za-z0-9_-]+)\s*$""")

internal fun sql(name: String): String {
    val path = "sql/$name"
    val stream =
        checkNotNull(Fixture::class.java.classLoader.getResourceAsStream(path)) {
            "Missing SQL fixture: $path"
        }
    return stream.use { it.readBytes().toString(Charsets.UTF_8) }.trim()
}

internal fun load(name: String): Script {
    val sections = linkedMapOf<String, StringBuilder>()
    var current: StringBuilder? = null
    sql(name).lineSequence().forEach { line ->
        val section = SECTION_MARKER.matchEntire(line.trim())?.groupValues?.get(1)
        if (section == null) {
            current?.appendLine(line)
        } else {
            check(section !in sections) { "Duplicate section '$section' in SQL fixture: $name" }
            current = StringBuilder()
            sections[section] = current
        }
    }
    check(sections.isNotEmpty()) { "SQL fixture has no '-- @section' markers: $name" }
    return Script(name, sections.mapValues { [_, body] -> body.toString().trim() })
}

internal class Script(
    private val name: String,
    private val sections: Map<String, String>,
) {
    operator fun get(section: String): String =
        sections[section]
            ?: error("No section '$section' in SQL fixture $name; available: ${sections.keys.joinToString()}")
}

private object Fixture
