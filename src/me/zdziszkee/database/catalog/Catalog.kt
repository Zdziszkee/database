package me.zdziszkee.database.catalog

import me.zdziszkee.database.data.Row
import me.zdziszkee.database.sql.ColumnType
import me.zdziszkee.database.sql.SqlException

internal data class Column(
    val name: String,
    val type: ColumnType,
)

@Suppress("UseDataClass") // identity + mutable row list: value equality would be wrong
internal class Table(
    val name: String,
    columns: List<Column>,
) {
    val columns: List<Column> = columns.toList()
    val columnNames: List<String> = this.columns.map { it.name }
    private val mutableRows: MutableList<Row> = mutableListOf()
    val rows: List<Row> get() = mutableRows

    fun addRow(row: Row) {
        mutableRows += row
    }
}

internal class Catalog {
    private val tables = LinkedHashMap<String, Table>()

    fun createTable(
        name: String,
        columns: List<Column>,
    ): Table {
        val key = name.lowercase()
        validateName(name, key)
        validateColumns(name, columns)
        val table = Table(name, columns)
        tables[key] = table
        return table
    }

    private fun validateName(
        name: String,
        key: String,
    ) {
        if (tables.containsKey(key)) throw SqlException("Table already exists: $name")
    }

    private fun validateColumns(
        name: String,
        columns: List<Column>,
    ) {
        if (columns.isEmpty()) throw SqlException("Table must have at least one column")
        if (columns.map { it.name.lowercase() }.toSet().size != columns.size) {
            throw SqlException("Duplicate column name in table $name")
        }
    }

    fun table(name: String): Table = tables[name.lowercase()] ?: throw SqlException("Unknown table: $name")
}
