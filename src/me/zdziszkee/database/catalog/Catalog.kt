package me.zdziszkee.database.catalog

import me.zdziszkee.database.frontend.ColumnType
import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value

internal data class Column(
    val name: String,
    val type: ColumnType,
)

/** A hash index over a fixed list of column positions. */
internal class TableIndex(
    val columns: List<Int>,
) {
    private val entries = LinkedHashMap<List<Value>, MutableList<Row>>()

    fun add(row: Row) {
        entries.getOrPut(key(row)) { mutableListOf() }.add(row)
    }

    fun remove(row: Row) {
        val key = key(row)
        val bucket = entries[key] ?: return
        bucket.remove(row)
        if (bucket.isEmpty()) entries.remove(key)
    }

    fun lookup(key: List<Value>): List<Row> = entries[key].orEmpty()

    fun copy(): TableIndex {
        val copy = TableIndex(columns)
        entries.forEach { (key, rows) -> copy.entries[key] = rows.toMutableList() }
        return copy
    }

    private fun key(row: Row): List<Value> = columns.map { row.values[it] }
}

internal class Table(
    val name: String,
    columns: List<Column>,
) {
    val columns: List<Column> = columns.toList()
    val columnNames: List<String> = this.columns.map { it.name }
    val rows: List<Row>
        field = mutableListOf()
    private val indexes = LinkedHashMap<String, TableIndex>()

    fun addRow(row: Row) {
        rows.add(row)
        indexes.values.forEach { it.add(row) }
    }

    fun updateRow(
        position: Int,
        row: Row,
    ) {
        val previous = rows[position]
        indexes.values.forEach {
            it.remove(previous)
            it.add(row)
        }
        rows[position] = row
    }

    fun deleteWhere(predicate: (Row) -> Boolean): Int {
        val deleted = rows.filter(predicate)
        if (deleted.isEmpty()) return 0
        indexes.values.forEach { index -> deleted.forEach(index::remove) }
        rows.removeAll(predicate)
        return deleted.size
    }

    fun createIndex(
        name: String,
        columns: List<Int>,
    ) {
        val index = TableIndex(columns)
        rows.forEach(index::add)
        indexes[name] = index
    }

    fun dropIndex(name: String) {
        indexes.remove(name)
    }

    fun indexLookup(
        name: String,
        key: List<Value>,
    ): List<Row>? = indexes[name]?.lookup(key)

    fun indexNames(): Set<String> = indexes.keys.toSet()

    fun snapshot(): TableState = TableState(rows.toList(), indexes.mapValues { it.value.copy() })

    fun restore(state: TableState) {
        rows.clear()
        rows.addAll(state.rows)
        indexes.clear()
        indexes.putAll(state.indexes.mapValues { it.value.copy() })
    }
}

internal data class TableState(
    val rows: List<Row>,
    val indexes: Map<String, TableIndex>,
)

internal data class IndexEntry(
    val name: String,
    val table: String,
    val columns: List<String>,
)

internal class Catalog {
    private val tables = LinkedHashMap<String, Table>()
    private val indexes = LinkedHashMap<String, IndexEntry>()

    val tableCount: Int get() = tables.size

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

    fun dropTable(name: String): Table {
        val key = name.lowercase()
        val table = tables.remove(key) ?: throw SqlException("Unknown table: $name")
        indexes.keys.filter { indexes.getValue(it).table == key }.forEach(indexes::remove)
        return table
    }

    fun createIndex(
        name: String,
        tableName: String,
        columns: List<String>,
    ): Table {
        val key = name.lowercase()
        if (indexes.containsKey(key)) throw SqlException("Index already exists: $name")
        val table = table(tableName)
        val positions =
            columns.map { column ->
                val position = table.columns.indexOfFirst { it.name.equals(column, ignoreCase = true) }
                if (position < 0) throw SqlException("Unknown column: $column")
                position
            }
        table.createIndex(key, positions)
        indexes[key] = IndexEntry(name, tableName.lowercase(), columns)
        return table
    }

    fun dropIndex(name: String) {
        val entry = indexes.remove(name.lowercase()) ?: throw SqlException("Unknown index: $name")
        tables[entry.table]?.dropIndex(name.lowercase())
    }

    fun indexOrNull(name: String): IndexEntry? = indexes[name.lowercase()]

    fun indexes(): List<IndexEntry> = indexes.values.toList()

    fun tables(): Collection<Table> = tables.values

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

    fun tableOrNull(name: String): Table? = tables[name.lowercase()]

    fun table(name: String): Table = tableOrNull(name) ?: throw SqlException("Unknown table: $name")

    fun snapshot(): CatalogState {
        val states = tables.mapValues { it.value.snapshot() }
        return CatalogState(LinkedHashMap(tables), states, LinkedHashMap(indexes))
    }

    fun restore(state: CatalogState) {
        tables.clear()
        state.tables.forEach { (key, table) ->
            table.restore(state.tableStates.getValue(key))
            tables[key] = table
        }
        indexes.clear()
        indexes.putAll(state.indexes)
    }
}

internal data class CatalogState(
    val tables: LinkedHashMap<String, Table>,
    val tableStates: Map<String, TableState>,
    val indexes: LinkedHashMap<String, IndexEntry>,
)
