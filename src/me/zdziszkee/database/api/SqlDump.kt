package me.zdziszkee.database.api

import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.storage.Value

/** Serializes a catalog to a replayable SQL script. */
internal object SqlDump {
    private const val HEADER = "-- subq dump v1"

    fun dump(catalog: Catalog): String =
        buildString {
            appendLine(HEADER)
            catalog.tables().forEach { table ->
                val columns = table.columns.joinToString(", ") { "${it.name} ${it.type}" }
                appendLine("CREATE TABLE ${table.name} ($columns);")
            }
            catalog.indexes().forEach { index ->
                val table = catalog.tableOrNull(index.table)?.name ?: index.table
                appendLine("CREATE INDEX ${index.name} ON $table (${index.columns.joinToString(", ")});")
            }
            catalog.tables().forEach { table ->
                if (table.rows.isNotEmpty()) {
                    val rows = table.rows.joinToString(", ") { row -> "(${row.values.joinToString(", ") { it.toSql() }})" }
                    appendLine("INSERT INTO ${table.name} VALUES $rows;")
                }
            }
        }

    private fun Value.toSql(): String =
        when (this) {
            is Value.Int -> value.toString()
            is Value.Text -> "'${value.replace("'", "''")}'"
            is Value.Bool -> if (value) "TRUE" else "FALSE"
            Value.Null -> "NULL"
        }
}
