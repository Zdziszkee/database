package me.zdziszkee.database.catalog

import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.frontend.Type
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value

private const val MULTIPLE_PRIMARY_KEYS_PREFIX = "Multiple primary keys in table "
private const val CONSTRAINT_ALREADY_EXISTS_PREFIX = "Constraint already exists: "

internal data class Column(
    val name: String,
    val type: Type,
    val notNull: Boolean = false,
    val unique: Boolean = false,
    val primaryKey: Boolean = false,
    val default: Expression? = null,
    val check: Expression? = null,
    val references: ForeignKey? = null,
)

internal data class ForeignKey(
    val columns: List<String>,
    val referencedTable: String,
    val referencedColumns: List<String>,
    val onDelete: Statement.ReferentialAction = Statement.ReferentialAction.NO_ACTION,
    val onUpdate: Statement.ReferentialAction = Statement.ReferentialAction.NO_ACTION,
    val name: String? = null,
)

internal data class View(
    val name: String,
    val query: Statement.Query,
    val columns: List<String>? = null,
)

internal data class Trigger(
    val name: String,
    val timing: Statement.TriggerTiming,
    val event: Statement.TriggerEvent,
    val table: String,
    val columns: List<String>? = null,
    val condition: Expression? = null,
    val body: List<Statement> = emptyList(),
)

internal class Index(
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

    fun copy(): Index {
        val copy = Index(columns)
        entries.forEach { [key, rows] -> copy.entries[key] = rows.toMutableList() }
        return copy
    }

    private fun key(row: Row): List<Value> = columns.map { row.values[it] }
}

internal class Table(
    name: String,
    columns: List<Column>,
) {
    var name: String = name
        private set

    var columns: List<Column> = columns.toList()
        private set

    val columnNames: List<String>
        get() = columns.map { it.name }

    val rows: List<Row>
        field = mutableListOf()

    private val indexes = LinkedHashMap<String, Index>()
    private var _primaryKeyColumns: List<String>? = null
    private val _uniqueSets = mutableListOf<List<String>>()
    private val _checks = mutableListOf<Expression>()
    private val _foreignKeys = mutableListOf<ForeignKey>()
    private val _namedConstraints = LinkedHashMap<String, Statement.TableConstraint>()

    val primaryKeyColumns: List<String>?
        get() = _primaryKeyColumns?.toList()

    val uniqueSets: List<List<String>>
        get() = _uniqueSets.map { it.toList() }

    val checks: List<Expression>
        get() = _checks.toList()

    val foreignKeys: List<ForeignKey>
        get() = _foreignKeys.toList()

    val namedConstraints: Map<String, Statement.TableConstraint>
        get() = LinkedHashMap(_namedConstraints)

    val constraintNames: Set<String>
        get() = _namedConstraints.keys.toSet()

    init {
        this.columns.forEach(::registerColumnFlags)
    }

    fun add(row: Row) {
        rows.add(row)
        indexes.values.forEach { it.add(row) }
    }

    fun update(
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

    fun replace(newRows: List<Row>) {
        rows.clear()
        rows.addAll(newRows)
        rebuildIndexes()
    }

    fun delete(predicate: (Row) -> Boolean): Int {
        val deleted = rows.filter(predicate)
        if (deleted.isEmpty()) return 0
        indexes.values.forEach { index -> deleted.forEach(index::remove) }
        rows.removeAll(predicate)
        return deleted.size
    }

    fun replaceAll(newRows: List<Row>) {
        rows.clear()
        rows.addAll(newRows)
        rebuildIndexes()
    }

    fun createIndex(
        name: String,
        columns: List<Int>,
    ) {
        val index = Index(columns)
        rows.forEach(index::add)
        indexes[name] = index
    }

    fun dropIndex(name: String) {
        indexes.remove(name)
    }

    fun reindex(name: String?) {
        if (name == null) {
            rebuildIndexes()
            return
        }
        val index = indexes[name.lowercase()] ?: return
        val rebuilt = Index(index.columns)
        rows.forEach(rebuilt::add)
        indexes[name.lowercase()] = rebuilt
    }

    fun lookup(
        name: String,
        key: List<Value>,
    ): List<Row>? = indexes[name]?.lookup(key)

    fun names(): Set<String> = indexes.keys.toSet()

    fun rename(newName: String) {
        name = newName
    }

    fun addColumn(
        column: Column,
        fill: Value,
    ) {
        if (columns.any { it.name.equals(column.name, ignoreCase = true) }) {
            throw Failure("Duplicate column name in table $name")
        }
        if (column.primaryKey && _primaryKeyColumns != null) {
            throw Failure(MULTIPLE_PRIMARY_KEYS_PREFIX + name)
        }
        column.references?.name?.let(::requireConstraintNameAvailable)
        columns = columns + column
        val previous = rows.toList()
        rows.clear()
        rows.addAll(previous.map { Row(it.values + fill) })
        rebuildIndexes()
        registerColumnFlags(column)
    }

    fun dropColumn(name: String): Boolean {
        val position = columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (position < 0) return false
        val dropped = columns[position].name
        val surviving = survivingIndexColumns(dropped)
        columns = columns.filterIndexed { index, _ -> index != position }
        val previous = rows.toList()
        rows.clear()
        rows.addAll(previous.map { row -> Row(row.values.filterIndexed { index, _ -> index != position }) })
        rebuildIndexes(surviving)
        removeColumnFromConstraints(dropped)
        return true
    }

    fun renameColumn(
        name: String,
        newName: String,
    ): Boolean {
        val position = columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (position < 0) return false
        if (columns.indices.any { it != position && columns[it].name.equals(newName, ignoreCase = true) }) {
            throw Failure("Duplicate column name in table ${this.name}")
        }

        fun renameIn(list: List<String>): List<String> = list.map { if (it.equals(name, ignoreCase = true)) newName else it }
        columns =
            columns.mapIndexed { index, column ->
                if (index == position) {
                    column.copy(
                        name = newName,
                        check = column.check?.let { renameColumnInExpression(it, name, newName) },
                        references = column.references?.copy(columns = renameIn(column.references.columns)),
                    )
                } else {
                    column
                }
            }
        _primaryKeyColumns = _primaryKeyColumns?.let { renameIn(it) }
        val renamedUniques = _uniqueSets.map { renameIn(it) }
        _uniqueSets.clear()
        _uniqueSets.addAll(renamedUniques)
        val renamedChecks = _checks.map { renameColumnInExpression(it, name, newName) }
        _checks.clear()
        _checks.addAll(renamedChecks)
        val renamedForeignKeys = _foreignKeys.map { it.copy(columns = renameIn(it.columns)) }
        _foreignKeys.clear()
        _foreignKeys.addAll(renamedForeignKeys)
        val rebuilt = LinkedHashMap<String, Statement.TableConstraint>()
        _namedConstraints.forEach { [constraintName, constraint] ->
            rebuilt[constraintName] =
                when (constraint) {
                    is Statement.TableConstraint.PrimaryKey -> {
                        constraint.copy(columns = renameIn(constraint.columns))
                    }

                    is Statement.TableConstraint.Unique -> {
                        constraint.copy(columns = renameIn(constraint.columns))
                    }

                    is Statement.TableConstraint.Check -> {
                        constraint.copy(expression = renameColumnInExpression(constraint.expression, name, newName))
                    }

                    is Statement.TableConstraint.ForeignKey -> {
                        constraint.copy(columns = renameIn(constraint.columns))
                    }
                }
        }
        _namedConstraints.clear()
        _namedConstraints.putAll(rebuilt)
        return true
    }

    fun renameReferencedTable(
        oldName: String,
        newName: String,
    ) {
        fun renameReference(foreignKey: ForeignKey): ForeignKey =
            if (foreignKey.referencedTable.equals(oldName, ignoreCase = true)) {
                foreignKey.copy(referencedTable = newName)
            } else {
                foreignKey
            }
        val renamedForeignKeys = _foreignKeys.map { renameReference(it) }
        _foreignKeys.clear()
        _foreignKeys.addAll(renamedForeignKeys)
        columns =
            columns.map { column ->
                val references = column.references
                if (references != null && references.referencedTable.equals(oldName, ignoreCase = true)) {
                    column.copy(references = references.copy(referencedTable = newName))
                } else {
                    column
                }
            }
        val rebuilt = LinkedHashMap<String, Statement.TableConstraint>()
        _namedConstraints.forEach { [constraintName, constraint] ->
            rebuilt[constraintName] =
                if (constraint is Statement.TableConstraint.ForeignKey &&
                    constraint.referencedTable.equals(oldName, ignoreCase = true)
                ) {
                    constraint.copy(referencedTable = newName)
                } else {
                    constraint
                }
        }
        _namedConstraints.clear()
        _namedConstraints.putAll(rebuilt)
    }

    fun renameReferencedColumn(
        referencedTableName: String,
        oldName: String,
        newName: String,
    ) {
        fun renameIn(list: List<String>): List<String> = list.map { if (it.equals(oldName, ignoreCase = true)) newName else it }

        fun renameReference(foreignKey: ForeignKey): ForeignKey =
            if (foreignKey.referencedTable.equals(referencedTableName, ignoreCase = true)) {
                foreignKey.copy(referencedColumns = renameIn(foreignKey.referencedColumns))
            } else {
                foreignKey
            }
        val renamedForeignKeys = _foreignKeys.map { renameReference(it) }
        _foreignKeys.clear()
        _foreignKeys.addAll(renamedForeignKeys)
        columns =
            columns.map { column ->
                val references = column.references
                if (references != null && references.referencedTable.equals(referencedTableName, ignoreCase = true)) {
                    column.copy(references = references.copy(referencedColumns = renameIn(references.referencedColumns)))
                } else {
                    column
                }
            }
        val rebuilt = LinkedHashMap<String, Statement.TableConstraint>()
        _namedConstraints.forEach { [constraintName, constraint] ->
            rebuilt[constraintName] =
                if (constraint is Statement.TableConstraint.ForeignKey &&
                    constraint.referencedTable.equals(referencedTableName, ignoreCase = true)
                ) {
                    constraint.copy(referencedColumns = renameIn(constraint.referencedColumns))
                } else {
                    constraint
                }
        }
        _namedConstraints.clear()
        _namedConstraints.putAll(rebuilt)
    }

    fun setDefault(
        name: String,
        expression: Expression?,
    ) {
        val position = columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (position < 0) throw unknownColumn(name)
        columns = columns.mapIndexed { index, column -> if (index == position) column.copy(default = expression) else column }
    }

    fun addTableConstraint(constraint: Statement.TableConstraint) {
        when (constraint) {
            is Statement.TableConstraint.PrimaryKey -> addPrimaryKey(constraint)
            is Statement.TableConstraint.Unique -> addUnique(constraint)
            is Statement.TableConstraint.Check -> addCheck(constraint)
            is Statement.TableConstraint.ForeignKey -> addForeignKey(constraint)
        }
    }

    fun dropConstraint(name: String): Boolean {
        val key = _namedConstraints.keys.firstOrNull { it.equals(name, ignoreCase = true) } ?: return false
        val constraint = _namedConstraints.getValue(key)
        _namedConstraints.remove(key)
        when (constraint) {
            is Statement.TableConstraint.PrimaryKey -> {
                if (_primaryKeyColumns?.equal(constraint.columns) == true) _primaryKeyColumns = null
            }

            is Statement.TableConstraint.Unique -> {
                removeUnique(constraint.columns)
            }

            is Statement.TableConstraint.Check -> {
                _checks.remove(constraint.expression)
            }

            is Statement.TableConstraint.ForeignKey -> {
                removeForeignKey(constraint)
            }
        }
        return true
    }

    fun snapshot(): Snapshot =
        Snapshot(
            rows = rows.toList(),
            indexes = indexes.mapValues { it.value.copy() },
            columns = columns.toList(),
            primaryKey = _primaryKeyColumns?.toList(),
            uniqueSets = _uniqueSets.map { it.toList() },
            checks = _checks.toList(),
            foreignKeys =
                _foreignKeys.map { foreignKey ->
                    val [columns, _, referencedColumns] = foreignKey
                    foreignKey.copy(columns = columns.toList(), referencedColumns = referencedColumns.toList())
                },
            namedConstraints = LinkedHashMap(_namedConstraints),
            name = name,
        )

    fun restore(state: Snapshot) {
        val [
            stateRows, stateIndexes, stateColumns, statePrimaryKey,
            stateUniques, stateChecks, stateForeignKeys, stateNamedConstraints, stateName,
        ] = state
        if (stateName.isNotEmpty()) name = stateName
        rows.clear()
        rows.addAll(stateRows)
        indexes.clear()
        indexes.putAll(stateIndexes.mapValues { it.value.copy() })
        if (stateColumns.isNotEmpty()) columns = stateColumns.toList()
        _primaryKeyColumns = statePrimaryKey?.toList()
        _uniqueSets.clear()
        _uniqueSets.addAll(stateUniques.map { it.toList() })
        _checks.clear()
        _checks.addAll(stateChecks)
        _foreignKeys.clear()
        _foreignKeys.addAll(
            stateForeignKeys.map { foreignKey ->
                val [columns, _, referencedColumns] = foreignKey
                foreignKey.copy(columns = columns.toList(), referencedColumns = referencedColumns.toList())
            },
        )
        _namedConstraints.clear()
        stateNamedConstraints.forEach { [constraintName, constraint] -> _namedConstraints[constraintName] = copyConstraint(constraint) }
    }

    private fun addPrimaryKey(constraint: Statement.TableConstraint.PrimaryKey) {
        constraint.columns.forEach(::requireColumn)
        if (_primaryKeyColumns != null) throw Failure(MULTIPLE_PRIMARY_KEYS_PREFIX + name)
        requireConstraintNameAvailable(constraint.name)
        _primaryKeyColumns = constraint.columns.toList()
        registerNamedConstraint(constraint)
    }

    private fun addUnique(constraint: Statement.TableConstraint.Unique) {
        constraint.columns.forEach(::requireColumn)
        requireConstraintNameAvailable(constraint.name)
        _uniqueSets += constraint.columns.toList()
        registerNamedConstraint(constraint)
    }

    private fun addCheck(constraint: Statement.TableConstraint.Check) {
        requireConstraintNameAvailable(constraint.name)
        _checks += constraint.expression
        registerNamedConstraint(constraint)
    }

    private fun addForeignKey(constraint: Statement.TableConstraint.ForeignKey) {
        constraint.columns.forEach(::requireColumn)
        requireConstraintNameAvailable(constraint.name)
        _foreignKeys += constraint.toForeignKey()
        registerNamedConstraint(constraint)
    }

    private fun registerColumnFlags(column: Column) {
        val [name, _, _, unique, primaryKey, _, check, references] = column
        if (primaryKey) {
            if (_primaryKeyColumns != null) throw Failure(MULTIPLE_PRIMARY_KEYS_PREFIX + name)
            _primaryKeyColumns = listOf(name)
        }
        if (unique) _uniqueSets += listOf(name)
        check?.let { _checks += it }
        references?.let { reference ->
            val [_, _, _, _, _, referenceName] = reference
            requireConstraintNameAvailable(referenceName)
            val foreignKey = reference.copy(columns = listOf(name))
            _foreignKeys += foreignKey
            referenceName?.let { registerNamedConstraint(foreignKey.toTableConstraint()) }
        }
    }

    private fun requireColumn(columnName: String) {
        if (columns.none { it.name.equals(columnName, ignoreCase = true) }) throw unknownColumn(columnName)
    }

    private fun requireConstraintNameAvailable(constraintName: String?) {
        if (constraintName == null) return
        if (_namedConstraints.keys.any { it.equals(constraintName, ignoreCase = true) }) {
            throw Failure(CONSTRAINT_ALREADY_EXISTS_PREFIX + constraintName)
        }
    }

    private fun registerNamedConstraint(constraint: Statement.TableConstraint) {
        val constraintName = constraintNameOf(constraint) ?: return
        _namedConstraints[constraintName] = constraint
    }

    private fun removeUnique(uniqueColumns: List<String>) {
        val position = _uniqueSets.indexOfFirst { it.equal(uniqueColumns) }
        if (position >= 0) _uniqueSets.removeAt(position)
    }

    private fun removeForeignKey(constraint: Statement.TableConstraint.ForeignKey) {
        val position = _foreignKeys.indexOfFirst { foreignKey -> matchesForeignKey(foreignKey, constraint) }
        if (position >= 0) _foreignKeys.removeAt(position)
    }

    private fun matchesForeignKey(
        foreignKey: ForeignKey,
        constraint: Statement.TableConstraint.ForeignKey,
    ): Boolean {
        val [
            foreignKeyColumns, foreignKeyReferencedTable, foreignKeyReferencedColumns,
            foreignKeyOnDelete, foreignKeyOnUpdate, foreignKeyName,
        ] = foreignKey
        val [columns, referencedTable, referencedColumns, onDelete, onUpdate, constraintName] = constraint
        if (foreignKeyName?.equals(constraintName, ignoreCase = true) == true) return true
        val columnsMatch = foreignKeyColumns.equal(columns)
        val referencedMatch =
            foreignKeyReferencedTable.equals(referencedTable, ignoreCase = true) &&
                foreignKeyReferencedColumns.equal(referencedColumns)
        val actionsMatch =
            foreignKeyOnDelete == onDelete.orNoAction() && foreignKeyOnUpdate == onUpdate.orNoAction()
        return columnsMatch && referencedMatch && actionsMatch
    }

    private fun survivingIndexColumns(dropped: String): LinkedHashMap<String, List<String>> {
        val surviving = LinkedHashMap<String, List<String>>()
        indexes.forEach { [indexName, index] ->
            val indexColumns = index.columns.map { columns[it].name }
            if (indexColumns.none { it.equals(dropped, ignoreCase = true) }) surviving[indexName] = indexColumns
        }
        return surviving
    }

    private fun rebuildIndexes() {
        val current = LinkedHashMap<String, List<String>>()
        indexes.forEach { [indexName, index] -> current[indexName] = index.columns.map { columns[it].name } }
        rebuildIndexes(current)
    }

    private fun rebuildIndexes(indexColumns: Map<String, List<String>>) {
        val rebuilt = LinkedHashMap<String, Index>()
        indexColumns.forEach { [indexName, indexColumnNames] ->
            val positions = indexColumnNames.map { indexColumn -> columns.indexOfFirst { it.name.equals(indexColumn, ignoreCase = true) } }
            val index = Index(positions)
            rows.forEach(index::add)
            rebuilt[indexName] = index
        }
        indexes.clear()
        indexes.putAll(rebuilt)
    }

    private fun removeColumnFromConstraints(dropped: String) {
        _primaryKeyColumns =
            _primaryKeyColumns
                ?.filterNot { it.equals(dropped, ignoreCase = true) }
                ?.takeIf { it.isNotEmpty() }
        val shrunk =
            _uniqueSets
                .map { unique -> unique.filterNot { it.equals(dropped, ignoreCase = true) } }
                .filter { it.isNotEmpty() }
        _uniqueSets.clear()
        _uniqueSets.addAll(shrunk)
        _checks.removeAll { expressionReferencesColumn(it, dropped) }
        shrinkForeignKeys(dropped)
        rebuildNamedConstraints(dropped)
    }

    private fun shrinkForeignKeys(dropped: String) {
        val shrunk = _foreignKeys.mapNotNull { foreignKey -> shrunkForeignKey(foreignKey, dropped) }
        _foreignKeys.clear()
        _foreignKeys.addAll(shrunk)
    }

    private fun shrunkForeignKey(
        foreignKey: ForeignKey,
        dropped: String,
    ): ForeignKey? {
        val [columns, referencedTable, referencedColumns] = foreignKey
        val local = columns.filterNot { it.equals(dropped, ignoreCase = true) }
        val isSelfReference = referencedTable.equals(name, ignoreCase = true)
        val referenced =
            if (isSelfReference) {
                referencedColumns.filterNot { it.equals(dropped, ignoreCase = true) }
            } else {
                referencedColumns
            }
        if (columns.isNotEmpty() && local.isEmpty()) return null
        if (isSelfReference && referencedColumns.isNotEmpty() && referenced.isEmpty()) return null
        return foreignKey.copy(columns = local, referencedColumns = referenced)
    }

    private fun rebuildNamedConstraints(dropped: String) {
        val rebuilt = LinkedHashMap<String, Statement.TableConstraint>()
        _namedConstraints.forEach { [constraintName, constraint] ->
            shrunkConstraint(constraint, dropped)?.let { rebuilt[constraintName] = it }
        }
        _namedConstraints.clear()
        _namedConstraints.putAll(rebuilt)
    }

    private fun shrunkConstraint(
        constraint: Statement.TableConstraint,
        dropped: String,
    ): Statement.TableConstraint? =
        when (constraint) {
            is Statement.TableConstraint.PrimaryKey -> {
                shrunkColumns(constraint.columns, dropped)?.let { constraint.copy(columns = it) }
            }

            is Statement.TableConstraint.Unique -> {
                shrunkColumns(constraint.columns, dropped)?.let { constraint.copy(columns = it) }
            }

            is Statement.TableConstraint.Check -> {
                if (expressionReferencesColumn(constraint.expression, dropped)) null else constraint
            }

            is Statement.TableConstraint.ForeignKey -> {
                shrunkTableForeignKey(constraint, dropped)
            }
        }

    private fun shrunkColumns(
        constraintColumns: List<String>,
        dropped: String,
    ): List<String>? = constraintColumns.filterNot { it.equals(dropped, ignoreCase = true) }.takeIf { it.isNotEmpty() }

    private fun shrunkTableForeignKey(
        constraint: Statement.TableConstraint.ForeignKey,
        dropped: String,
    ): Statement.TableConstraint.ForeignKey? {
        val [columns, _, referencedColumns] = shrunkForeignKey(constraint.toForeignKey(), dropped) ?: return null
        return constraint.copy(columns = columns, referencedColumns = referencedColumns)
    }
}

internal data class Snapshot(
    val rows: List<Row>,
    val indexes: Map<String, Index>,
    val columns: List<Column> = emptyList(),
    val primaryKey: List<String>? = null,
    val uniqueSets: List<List<String>> = emptyList(),
    val checks: List<Expression> = emptyList(),
    val foreignKeys: List<ForeignKey> = emptyList(),
    val namedConstraints: Map<String, Statement.TableConstraint> = emptyMap(),
    val name: String = "",
)

internal data class IndexEntry(
    val name: String,
    val table: String,
    val columns: List<String>,
    val unique: Boolean = false,
)

internal class Catalog {
    private val tables = LinkedHashMap<String, Table>()
    private val indexes = LinkedHashMap<String, IndexEntry>()
    private val views = LinkedHashMap<String, View>()
    private val triggers = LinkedHashMap<String, Trigger>()
    private val constraintRegistry = LinkedHashMap<String, String>()

    val tableCount: Int get() = tables.size

    val viewCount: Int get() = views.size

    fun createTable(
        name: String,
        columns: List<Column>,
        constraints: List<Statement.TableConstraint> = emptyList(),
    ): Table {
        val key = name.lowercase()
        validateName(name, key)
        validateColumns(name, columns)
        val constraintNames = collectedConstraintNames(columns, constraints)
        validateNewConstraintNames(constraintNames)
        val table = Table(name, columns)
        constraints.forEach(table::addTableConstraint)
        table.foreignKeys.forEach { foreignKey -> validateForeignKey(table, foreignKey) }
        tables[key] = table
        constraintNames.forEach { constraintRegistry[it.lowercase()] = key }
        return table
    }

    fun dropTable(name: String): Table {
        val key = name.lowercase()
        val table = tables.remove(key) ?: throw Failure("Unknown table: $name")
        indexes.keys.filter { indexes.getValue(it).table == key }.forEach(indexes::remove)
        triggers.keys.filter { triggers.getValue(it).table.equals(key, ignoreCase = true) }.forEach(triggers::remove)
        constraintRegistry.keys.filter { constraintRegistry[it] == key }.forEach(constraintRegistry::remove)
        return table
    }

    fun createCte(
        name: String,
        query: Statement.Query,
        columns: List<String>? = null,
    ): View? {
        val key = name.lowercase()
        val previous = views[key]
        views[key] = View(name, query, columns)
        return previous
    }

    fun restoreCte(
        name: String,
        previous: View?,
    ) {
        val key = name.lowercase()
        if (previous == null) {
            views.remove(key)
        } else {
            views[key] = previous
        }
    }

    fun renameTable(
        oldName: String,
        newName: String,
    ): Table {
        val table = table(oldName)
        val oldKey = oldName.lowercase()
        val newKey = newName.lowercase()
        if (newKey != oldKey) {
            validateName(newName, newKey)
            val rebuiltTables = LinkedHashMap<String, Table>()
            tables.forEach { [key, value] -> rebuiltTables[if (key == oldKey) newKey else key] = value }
            tables.clear()
            tables.putAll(rebuiltTables)
            indexes.keys.filter { indexes.getValue(it).table == oldKey }.forEach { indexName ->
                indexes[indexName] = indexes.getValue(indexName).copy(table = newKey)
            }
            constraintRegistry.keys.filter { constraintRegistry[it] == oldKey }.forEach { constraintRegistry[it] = newKey }
        }
        table.rename(newName)
        tables.values.forEach { it.renameReferencedTable(oldName, newName) }
        return table
    }

    fun createView(
        name: String,
        query: Statement.Query,
        columns: List<String>? = null,
    ): View {
        val key = name.lowercase()
        if (tables.containsKey(key)) throw Failure("Table already exists: $name")
        if (views.containsKey(key)) throw Failure("View already exists: $name")
        val view = View(name, query, columns)
        views[key] = view
        return view
    }

    fun dropView(name: String): View {
        val key = name.lowercase()
        return views.remove(key) ?: throw Failure("Unknown view: $name")
    }

    fun viewOrNull(name: String): View? = views[name.lowercase()]

    fun views(): List<View> = views.values.toList()

    fun addColumn(
        tableName: String,
        column: Column,
        fill: Value,
    ): Table {
        val table = table(tableName)
        column.references?.name?.let { constraintName ->
            if (constraintRegistry.containsKey(constraintName.lowercase())) {
                throw Failure(CONSTRAINT_ALREADY_EXISTS_PREFIX + constraintName)
            }
        }
        column.references?.let { reference -> validateAddedForeignKey(table, column, reference.copy(columns = listOf(column.name))) }
        table.addColumn(column, fill)
        column.references?.name?.let { constraintRegistry[it.lowercase()] = tableName.lowercase() }
        return table
    }

    fun dropColumn(
        tableName: String,
        columnName: String,
    ): Boolean {
        val table = table(tableName)
        val key = tableName.lowercase()
        if (!table.dropColumn(columnName)) return false
        val affected =
            indexes.keys.filter { indexName ->
                val [_, entryTable, entryColumns] = indexes.getValue(indexName)
                entryTable == key && entryColumns.any { it.equals(columnName, ignoreCase = true) }
            }
        affected.forEach(indexes::remove)
        removeStaleConstraints(key)
        return true
    }

    fun renameColumn(
        tableName: String,
        columnName: String,
        newName: String,
    ): Boolean {
        val table = table(tableName)
        if (!table.renameColumn(columnName, newName)) return false
        val key = tableName.lowercase()
        indexes.keys
            .filter { indexName ->
                val entry = indexes.getValue(indexName)
                entry.table == key && entry.columns.any { it.equals(columnName, ignoreCase = true) }
            }.forEach { indexName ->
                val entry = indexes.getValue(indexName)
                indexes[indexName] =
                    entry.copy(columns = entry.columns.map { if (it.equals(columnName, ignoreCase = true)) newName else it })
            }
        tables.values.forEach { it.renameReferencedColumn(table.name, columnName, newName) }
        return true
    }

    fun addConstraint(
        tableName: String,
        constraint: Statement.TableConstraint,
    ): Table {
        val table = table(tableName)
        val constraintName = constraintNameOf(constraint)
        if (constraintName != null && constraintRegistry.containsKey(constraintName.lowercase())) {
            throw Failure(CONSTRAINT_ALREADY_EXISTS_PREFIX + constraintName)
        }
        if (constraint is Statement.TableConstraint.ForeignKey) validateForeignKey(table, constraint.toForeignKey())
        table.addTableConstraint(constraint)
        if (constraintName != null) constraintRegistry[constraintName.lowercase()] = tableName.lowercase()
        return table
    }

    fun dropConstraint(name: String): Boolean {
        val key = name.lowercase()
        val tableKey = constraintRegistry[key] ?: throw Failure("Unknown constraint: $name")
        val table = tables[tableKey]
        if (table == null) {
            constraintRegistry.remove(key)
            throw Failure("Unknown constraint: $name")
        }
        val dropped = table.dropConstraint(name)
        constraintRegistry.remove(key)
        return dropped
    }

    fun setDefault(
        tableName: String,
        column: String,
        expression: Expression?,
    ): Table {
        val table = table(tableName)
        table.setDefault(column, expression)
        return table
    }

    fun createIndex(
        name: String,
        tableName: String,
        columns: List<String>,
        unique: Boolean = false,
    ): Table {
        val key = name.lowercase()
        if (indexes.containsKey(key)) throw Failure("Index already exists: $name")
        val table = table(tableName)
        val positions =
            columns.map { column ->
                val position = table.columns.indexOfFirst { it.name.equals(column, ignoreCase = true) }
                if (position < 0) throw Failure("Unknown column: $column")
                position
            }
        table.createIndex(key, positions)
        indexes[key] = IndexEntry(name, tableName.lowercase(), columns, unique)
        return table
    }

    fun dropIndex(name: String) {
        val entry = indexes.remove(name.lowercase()) ?: throw Failure("Unknown index: $name")
        tables[entry.table]?.dropIndex(name.lowercase())
    }

    fun reindex(name: String?) {
        if (name == null) {
            tables.values.forEach { it.reindex(null) }
            return
        }
        val entry = indexes[name.lowercase()]
        if (entry != null) {
            tables[entry.table]?.reindex(name)
            return
        }
        val table = tables[name.lowercase()] ?: throw Failure("Unknown index: $name")
        table.reindex(null)
    }

    fun createTrigger(trigger: Trigger): Table {
        val key = trigger.name.lowercase()
        if (triggers.containsKey(key)) throw Failure("Trigger already exists: ${trigger.name}")
        val table = table(trigger.table)
        trigger.columns?.forEach { column ->
            if (table.columns.none { it.name.equals(column, ignoreCase = true) }) {
                throw Failure("Unknown column: $column")
            }
        }
        triggers[key] = trigger.copy(table = table.name.lowercase())
        return table
    }

    fun dropTrigger(name: String) {
        triggers.remove(name.lowercase()) ?: throw Failure("Unknown trigger: $name")
    }

    fun triggerOrNull(name: String): Trigger? = triggers[name.lowercase()]

    fun triggers(): List<Trigger> = triggers.values.toList()

    fun triggersFor(
        tableName: String,
        timing: Statement.TriggerTiming,
        event: Statement.TriggerEvent,
    ): List<Trigger> =
        triggers.values.filter {
            it.table.equals(tableName, ignoreCase = true) && it.timing == timing && it.event == event
        }

    fun indexOrNull(name: String): IndexEntry? = indexes[name.lowercase()]

    fun indexes(): List<IndexEntry> = indexes.values.toList()

    fun tables(): Collection<Table> = tables.values

    fun tableOrNull(name: String): Table? = tables[name.lowercase()]

    fun table(name: String): Table = tableOrNull(name) ?: throw Failure("Unknown table: $name")

    fun snapshot(): State {
        val states = tables.mapValues { it.value.snapshot() }
        return State(
            tables = LinkedHashMap(tables),
            snapshots = states,
            indexes = LinkedHashMap(indexes),
            views = LinkedHashMap(views),
            constraints = LinkedHashMap(constraintRegistry),
            triggers = LinkedHashMap(triggers),
        )
    }

    fun restore(state: State) {
        val [stateTables, stateSnapshots, stateIndexes, stateViews, stateConstraints, stateTriggers] = state
        tables.clear()
        stateTables.forEach { [key, table] ->
            table.restore(stateSnapshots.getValue(key))
            tables[key] = table
        }
        indexes.clear()
        indexes.putAll(stateIndexes)
        views.clear()
        views.putAll(stateViews)
        constraintRegistry.clear()
        constraintRegistry.putAll(stateConstraints)
        triggers.clear()
        triggers.putAll(stateTriggers)
        if (constraintRegistry.isEmpty()) {
            tables.forEach { [tableKey, table] -> table.constraintNames.forEach { constraintRegistry[it.lowercase()] = tableKey } }
        }
    }

    private fun validateName(
        name: String,
        key: String,
    ) {
        if (tables.containsKey(key)) throw Failure("Table already exists: $name")
        if (views.containsKey(key)) throw Failure("View already exists: $name")
    }

    private fun validateColumns(
        name: String,
        columns: List<Column>,
    ) {
        if (columns.isEmpty()) throw Failure("Table must have at least one column")
        if (columns.map { it.name.lowercase() }.toSet().size != columns.size) {
            throw Failure("Duplicate column name in table $name")
        }
    }

    private fun collectedConstraintNames(
        columns: List<Column>,
        constraints: List<Statement.TableConstraint>,
    ): List<String> {
        val names = mutableListOf<String>()
        columns.forEach { it.references?.name?.let(names::add) }
        constraints.forEach { constraintNameOf(it)?.let(names::add) }
        return names
    }

    private fun validateNewConstraintNames(names: List<String>) {
        val seen = mutableSetOf<String>()
        names.forEach { constraintName ->
            val key = constraintName.lowercase()
            if (key in seen || constraintRegistry.containsKey(key)) {
                throw Failure(CONSTRAINT_ALREADY_EXISTS_PREFIX + constraintName)
            }
            seen += key
        }
    }

    private fun referencedTable(
        owner: Table,
        foreignKey: ForeignKey,
    ): Table {
        val [_, referencedTableName] = foreignKey
        return if (referencedTableName.equals(owner.name, ignoreCase = true)) owner else table(referencedTableName)
    }

    private fun validateForeignKey(
        owner: Table,
        foreignKey: ForeignKey,
    ) {
        val parent = referencedTable(owner, foreignKey)
        validateForeignKey(owner.columns, parent.columns, parent.primaryKeyColumns, parent.uniqueSets, foreignKey)
    }

    private fun validateAddedForeignKey(
        owner: Table,
        column: Column,
        foreignKey: ForeignKey,
    ) {
        val parent = referencedTable(owner, foreignKey)
        val isOwner = parent === owner
        val parentColumns = if (isOwner) owner.columns + column else parent.columns
        val effectivePrimaryKey =
            if (isOwner && column.primaryKey && owner.primaryKeyColumns == null) listOf(column.name) else parent.primaryKeyColumns
        val effectiveUniques = if (isOwner && column.unique) parent.uniqueSets + listOf(listOf(column.name)) else parent.uniqueSets
        validateForeignKey(owner.columns + column, parentColumns, effectivePrimaryKey, effectiveUniques, foreignKey)
    }

    private fun validateForeignKey(
        ownerColumns: List<Column>,
        parentColumns: List<Column>,
        primaryKey: List<String>?,
        uniqueSets: List<List<String>>,
        foreignKey: ForeignKey,
    ) {
        val [columns, _, referencedColumns] = foreignKey
        columns.forEach { localColumn ->
            if (ownerColumns.none { it.name.equals(localColumn, ignoreCase = true) }) throw unknownColumn(localColumn)
        }
        referencedColumns.forEach { referencedColumn ->
            if (parentColumns.none { it.name.equals(referencedColumn, ignoreCase = true) }) throw unknownColumn(referencedColumn)
        }
        val matchesPrimaryKey = primaryKey?.equal(referencedColumns) == true
        val matchesUnique = uniqueSets.any { it.equal(referencedColumns) }
        if (!matchesPrimaryKey && !matchesUnique) {
            fail("Foreign key references columns that are not a primary key or unique constraint")
        }
    }

    private fun removeStaleConstraints(tableKey: String) {
        val table = tables[tableKey] ?: return
        val current = table.constraintNames.map { it.lowercase() }.toSet()
        constraintRegistry.keys
            .filter { constraintRegistry[it] == tableKey && it.lowercase() !in current }
            .forEach(constraintRegistry::remove)
    }
}

internal data class State(
    val tables: LinkedHashMap<String, Table>,
    val snapshots: Map<String, Snapshot>,
    val indexes: LinkedHashMap<String, IndexEntry>,
    val views: LinkedHashMap<String, View> = LinkedHashMap(),
    val constraints: LinkedHashMap<String, String> = LinkedHashMap(),
    val triggers: LinkedHashMap<String, Trigger> = LinkedHashMap(),
)

private fun unknownColumn(columnName: String): Nothing = throw Failure("Unknown column: $columnName")

private fun fail(message: String): Nothing = throw Failure(message)

private fun List<String>.equal(other: List<String>): Boolean =
    size == other.size && zip(other).all { [left, right] -> left.equals(right, ignoreCase = true) }

private fun Statement.ReferentialAction?.orNoAction(): Statement.ReferentialAction = this ?: Statement.ReferentialAction.NO_ACTION

private fun constraintNameOf(constraint: Statement.TableConstraint): String? =
    when (constraint) {
        is Statement.TableConstraint.PrimaryKey -> constraint.name
        is Statement.TableConstraint.Unique -> constraint.name
        is Statement.TableConstraint.Check -> constraint.name
        is Statement.TableConstraint.ForeignKey -> constraint.name
    }

private fun Statement.TableConstraint.ForeignKey.toForeignKey(): ForeignKey {
    val [columns, referencedTable, referencedColumns, onDelete, onUpdate, name] = this
    return ForeignKey(
        columns = columns.toList(),
        referencedTable = referencedTable,
        referencedColumns = referencedColumns.toList(),
        onDelete = onDelete.orNoAction(),
        onUpdate = onUpdate.orNoAction(),
        name = name,
    )
}

private fun ForeignKey.toTableConstraint(): Statement.TableConstraint.ForeignKey {
    val [columns, referencedTable, referencedColumns, onDelete, onUpdate, name] = this
    return Statement.TableConstraint.ForeignKey(
        columns = columns.toList(),
        referencedTable = referencedTable,
        referencedColumns = referencedColumns.toList(),
        onDelete = onDelete,
        onUpdate = onUpdate,
        name = name,
    )
}

private fun copyConstraint(constraint: Statement.TableConstraint): Statement.TableConstraint =
    when (constraint) {
        is Statement.TableConstraint.PrimaryKey -> {
            constraint.copy(columns = constraint.columns.toList())
        }

        is Statement.TableConstraint.Unique -> {
            constraint.copy(columns = constraint.columns.toList())
        }

        is Statement.TableConstraint.Check -> {
            constraint.copy()
        }

        is Statement.TableConstraint.ForeignKey -> {
            val [columns, _, referencedColumns] = constraint
            constraint.copy(columns = columns.toList(), referencedColumns = referencedColumns.toList())
        }
    }

private fun expressionReferencesColumn(
    expression: Expression,
    columnName: String,
): Boolean =
    when (expression) {
        is Expression.Column -> {
            expression.name.equals(columnName, ignoreCase = true)
        }

        is Expression.Binary -> {
            val [left, _, right] = expression
            expressionReferencesColumn(left, columnName) || expressionReferencesColumn(right, columnName)
        }

        is Expression.Not -> {
            expressionReferencesColumn(expression.operand, columnName)
        }

        is Expression.Function -> {
            expression.arguments.any { argument -> expressionReferencesColumn(argument, columnName) }
        }

        is Expression.Literal -> {
            false
        }

        else -> {
            expression.toString().contains(columnName, ignoreCase = true)
        }
    }

private fun renameColumnInExpression(
    expression: Expression,
    oldName: String,
    newName: String,
): Expression =
    when (expression) {
        is Expression.Column -> {
            if (expression.name.equals(oldName, ignoreCase = true)) expression.copy(name = newName) else expression
        }

        is Expression.Binary -> {
            expression.copy(
                left = renameColumnInExpression(expression.left, oldName, newName),
                right = renameColumnInExpression(expression.right, oldName, newName),
            )
        }

        is Expression.Not -> {
            expression.copy(operand = renameColumnInExpression(expression.operand, oldName, newName))
        }

        is Expression.Minus -> {
            expression.copy(operand = renameColumnInExpression(expression.operand, oldName, newName))
        }

        is Expression.IsNull -> {
            expression.copy(operand = renameColumnInExpression(expression.operand, oldName, newName))
        }

        is Expression.Function -> {
            expression.copy(arguments = expression.arguments.map { renameColumnInExpression(it, oldName, newName) })
        }

        is Expression.ScalarFunction -> {
            expression.copy(arguments = expression.arguments.map { renameColumnInExpression(it, oldName, newName) })
        }

        is Expression.In -> {
            expression.copy(
                operand = renameColumnInExpression(expression.operand, oldName, newName),
                elements = expression.elements.map { renameColumnInExpression(it, oldName, newName) },
            )
        }

        is Expression.Between -> {
            expression.copy(
                operand = renameColumnInExpression(expression.operand, oldName, newName),
                low = renameColumnInExpression(expression.low, oldName, newName),
                high = renameColumnInExpression(expression.high, oldName, newName),
            )
        }

        is Expression.Like -> {
            expression.copy(
                operand = renameColumnInExpression(expression.operand, oldName, newName),
                pattern = renameColumnInExpression(expression.pattern, oldName, newName),
                escape = expression.escape?.let { renameColumnInExpression(it, oldName, newName) },
            )
        }

        is Expression.Case -> {
            expression.copy(
                operand = expression.operand?.let { renameColumnInExpression(it, oldName, newName) },
                whens =
                    expression.whens.map { whenClause ->
                        whenClause.copy(
                            condition = renameColumnInExpression(whenClause.condition, oldName, newName),
                            result = renameColumnInExpression(whenClause.result, oldName, newName),
                        )
                    },
                elseResult = expression.elseResult?.let { renameColumnInExpression(it, oldName, newName) },
            )
        }

        is Expression.Cast -> {
            expression.copy(operand = renameColumnInExpression(expression.operand, oldName, newName))
        }

        is Expression.Literal, is Expression.DefaultValue, is Expression.Exists, is Expression.Subquery,
        is Expression.Quantified, is Expression.Placeholder,
        -> {
            expression
        }
    }
