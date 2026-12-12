package me.zdziszkee.database.execution

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.ForeignKey
import me.zdziszkee.database.catalog.State
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.catalog.Trigger
import me.zdziszkee.database.catalog.View
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.frontend.Type
import me.zdziszkee.database.frontend.compare
import me.zdziszkee.database.frontend.syntax.ColumnReference
import me.zdziszkee.database.frontend.syntax.Context
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Runner
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.frontend.syntax.asBooleanOrNull
import me.zdziszkee.database.frontend.syntax.asPredicate
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal
import java.math.RoundingMode

private const val WHERE = "WHERE"
private const val WHEN = "WHEN"
private const val HANDLED_BY_EXECUTE = "Handled by execute"
private const val JOIN_ON = "JOIN ON"
private const val HAVING = "HAVING"
private const val CHECK = "CHECK"
private const val COUNT = "COUNT"
private const val SUM = "SUM"
private const val AVG = "AVG"
private const val MIN = "MIN"
private const val MAX = "MAX"
private const val UNKNOWN_COLUMN_PREFIX = "Unknown column: "
private const val UNKNOWN_SAVEPOINT_PREFIX = "Unknown savepoint: "
private const val NO_TRANSACTION_IN_PROGRESS = "No transaction in progress"
private const val COLUMN_MUST_NOT_BE_NULL_PREFIX = "Column '"
private const val COLUMN_MUST_NOT_BE_NULL_SUFFIX = "' must not be NULL"

private fun fail(message: String): Nothing = throw Failure(message)

internal class Executor(
    private val catalog: Catalog,
) {
    private val runner = Runner { query, outer -> executeQuery(query, outer).second }

    private var transaction: State? = null
    private var firingTriggers: Boolean = false
    private val savepoints = LinkedHashMap<String, State>()

    val inTransaction: Boolean get() = transaction != null

    fun execute(statement: Statement): Query = execute(statement, null)

    private fun execute(
        statement: Statement,
        outer: Context?,
    ): Query =
        when (statement) {
            is Statement.Create,
            is Statement.CreateIndex,
            is Statement.Reindex,
            is Statement.DropTable,
            is Statement.DropIndex,
            is Statement.AlterTable,
            is Statement.CreateView,
            is Statement.DropView,
            is Statement.CreateTrigger,
            is Statement.DropTrigger,
            -> dataDefinition(statement)

            is Statement.Insert,
            is Statement.Query,
            is Statement.Update,
            is Statement.Delete,
            -> dataManipulation(statement, outer)

            is Statement.Begin,
            is Statement.Commit,
            is Statement.Rollback,
            is Statement.Savepoint,
            is Statement.ReleaseSavepoint,
            is Statement.RollbackToSavepoint,
            -> transaction(statement)
        }

    private fun dataDefinition(statement: Statement): Query =
        when (statement) {
            is Statement.Create -> create(statement)
            is Statement.CreateIndex -> createIndex(statement)
            is Statement.Reindex -> reindex(statement)
            is Statement.DropTable -> dropTable(statement)
            is Statement.DropIndex -> dropIndex(statement)
            is Statement.AlterTable -> alter(statement)
            is Statement.CreateView -> createView(statement)
            is Statement.DropView -> dropView(statement)
            is Statement.CreateTrigger -> createTrigger(statement)
            is Statement.DropTrigger -> dropTrigger(statement)
            else -> error(HANDLED_BY_EXECUTE)
        }

    private fun dataManipulation(
        statement: Statement,
        outer: Context?,
    ): Query =
        when (statement) {
            is Statement.Insert -> insert(statement, outer)
            is Statement.Query -> queryResult(statement, outer)
            is Statement.Update -> update(statement, outer)
            is Statement.Delete -> delete(statement, outer)
            else -> error(HANDLED_BY_EXECUTE)
        }

    private fun transaction(statement: Statement): Query =
        when (statement) {
            is Statement.Begin -> begin()
            is Statement.Commit -> commit()
            is Statement.Rollback -> rollback()
            is Statement.Savepoint -> savepoint(statement.name)
            is Statement.ReleaseSavepoint -> releaseSavepoint(statement.name)
            is Statement.RollbackToSavepoint -> rollbackToSavepoint(statement.name)
            else -> error(HANDLED_BY_EXECUTE)
        }

    private fun queryResult(
        query: Statement.Query,
        outer: Context?,
    ): Query {
        val [names, rows] = executeQuery(query, outer)
        return Rows(names, rows.iterator())
    }

    fun executeQuery(
        query: Statement.Query,
        outer: Context?,
    ): Pair<List<String>, List<Row>> =
        when (query) {
            is Statement.Select -> executeSelect(query, outer)
            is Statement.Compound -> executeCompound(query, outer)
            is Statement.WithQuery -> executeWith(query, outer)
        }

    private fun executeWith(
        withQuery: Statement.WithQuery,
        outer: Context?,
    ): Pair<List<String>, List<Row>> {
        val [ctes, query] = withQuery
        val previous = mutableListOf<Pair<String, View?>>()
        try {
            for (cte in ctes) {
                previous += cte.name to catalog.createCte(cte.name, cte.query, cte.columns)
            }
            return executeQuery(query, outer)
        } finally {
            for ((name, view) in previous.asReversed()) {
                catalog.restoreCte(name, view)
            }
        }
    }

    private fun context(
        schema: List<ColumnReference>,
        row: Row,
        outer: Context? = null,
    ): Context = Context(schema, row, outer, runner)

    private fun emptyContext(): Context = context(emptyList(), Row(emptyList()))

    private fun create(statement: Statement.Create): Query {
        if (statement.ifNotExists && (catalog.tableOrNull(statement.name) != null || catalog.viewOrNull(statement.name) != null)) {
            return Command("Table '${statement.name}' already exists")
        }
        val converted = statement.columns.map { convertColumn(it, statement.name, statement) }
        val columns = converted.map { [column, _] -> column }
        val constraints = statement.constraints + converted.flatMap { [_, named] -> named }
        val schema = columns.map { ColumnReference(it.name, statement.name) }
        columns.forEach { [_, _, _, _, _, default, check, _] ->
            check?.let { validateCheckExpression(it, schema) }
            default?.let {
                validateFunctions(it, allowAggregates = false)
                validateColumns(it, emptyList(), null)
            }
        }
        catalog.createTable(statement.name, columns, constraints)
        return Command("Table '${statement.name}' created")
    }

    private fun convertColumn(
        statementColumn: Statement.Column,
        ownerTable: String,
        create: Statement.Create?,
    ): Pair<Column, List<Statement.TableConstraint>> {
        val [columnName, columnType, constraints] = statementColumn
        var notNull = false
        var unique = false
        var primaryKey = false
        var default: Expression? = null
        var check: Expression? = null
        var references: ForeignKey? = null
        val named = mutableListOf<Statement.TableConstraint>()
        constraints.forEach { constraint ->
            when (constraint) {
                is Statement.ColumnConstraint.NotNull -> {
                    notNull = true
                }

                is Statement.ColumnConstraint.PrimaryKey -> {
                    val name = constraint.name
                    if (name == null) {
                        primaryKey = true
                    } else {
                        named += Statement.TableConstraint.PrimaryKey(listOf(columnName), name)
                    }
                }

                is Statement.ColumnConstraint.Unique -> {
                    val name = constraint.name
                    if (name == null) {
                        unique = true
                    } else {
                        named += Statement.TableConstraint.Unique(listOf(columnName), name)
                    }
                }

                is Statement.ColumnConstraint.DefaultValue -> {
                    default = constraint.expression
                }

                is Statement.ColumnConstraint.Check -> {
                    check = combineChecks(check, constraint.expression)
                }

                is Statement.ColumnConstraint.References -> {
                    val [referencedTable, referencedColumns, onDelete, onUpdate] = constraint
                    references =
                        ForeignKey(
                            columns = listOf(columnName),
                            referencedTable = referencedTable,
                            referencedColumns =
                                resolveReferenceColumns(
                                    referencedTable,
                                    referencedColumns,
                                    columnName,
                                    ownerTable,
                                    create,
                                ),
                            onDelete = onDelete ?: Statement.ReferentialAction.NO_ACTION,
                            onUpdate = onUpdate ?: Statement.ReferentialAction.NO_ACTION,
                        )
                }
            }
        }
        val column =
            Column(
                name = columnName,
                type = columnType,
                notNull = notNull,
                unique = unique,
                primaryKey = primaryKey,
                default = default,
                check = check,
                references = references,
            )
        return column to named
    }

    private fun combineChecks(
        existing: Expression?,
        next: Expression,
    ): Expression = if (existing == null) next else Expression.Binary(existing, Expression.Operator.AND, next)

    private fun resolveReferenceColumns(
        referencedTable: String,
        given: List<String>,
        ownColumn: String,
        ownerTable: String,
        create: Statement.Create?,
    ): List<String> {
        if (given.isNotEmpty()) return given
        if (referencedTable.equals(ownerTable, ignoreCase = true)) {
            if (create != null) {
                val ownPrimaryKey = createPrimaryKeyColumns(create)
                if (ownPrimaryKey.isNotEmpty()) return ownPrimaryKey
            }
            return listOf(ownColumn)
        }
        val parent = catalog.tableOrNull(referencedTable)
        return parent?.primaryKeyColumns?.takeIf { it.isNotEmpty() } ?: listOf(ownColumn)
    }

    private fun createPrimaryKeyColumns(statement: Statement.Create): List<String> {
        val [_, columns, constraints] = statement
        val tablePrimaryKey =
            constraints.filterIsInstance<Statement.TableConstraint.PrimaryKey>().firstOrNull()
        if (tablePrimaryKey != null) return tablePrimaryKey.columns
        return columns
            .filter { column -> column.constraints.any { it is Statement.ColumnConstraint.PrimaryKey } }
            .map { it.name }
    }

    private fun createIndex(statement: Statement.CreateIndex): Query {
        val [name, table, columns, ifNotExists, unique] = statement
        if (ifNotExists && catalog.indexOrNull(name) != null) return Command("Index '$name' already exists")
        if (unique) validateUniqueIndex(catalog.table(table), columns)
        catalog.createIndex(name, table, columns, unique)
        return Command("Index '$name' created")
    }

    private fun validateUniqueIndex(
        table: Table,
        columns: List<String>,
    ) {
        val indexes = columns.map { columnIndex(table, it) }
        val seen = mutableSetOf<List<Value>>()
        for (row in table.rows) {
            val values = indexes.map { row.values[it] }
            if (values.none { it is Value.Null } && !seen.add(values.map(::canonicalValue))) {
                throw Failure(uniqueMessage(columns, values))
            }
        }
    }

    private fun reindex(statement: Statement.Reindex): Query {
        val [name] = statement
        catalog.reindex(name)
        return Command(if (name == null) "All indexes reindexed" else "'$name' reindexed")
    }

    private fun createTrigger(statement: Statement.CreateTrigger): Query {
        val [name, timing, event, tableName, columns, condition, body] = statement
        val table = catalog.table(tableName)
        condition?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, triggerSchema(table), null)
        }
        catalog.createTrigger(Trigger(name, timing, event, tableName, columns, condition, body))
        return Command("Trigger '$name' created")
    }

    private fun dropTrigger(statement: Statement.DropTrigger): Query {
        val [name, ifExists] = statement
        if (ifExists && catalog.triggerOrNull(name) == null) return Command("Trigger '$name' does not exist")
        catalog.dropTrigger(name)
        return Command("Trigger '$name' dropped")
    }

    private fun triggerSchema(table: Table): List<ColumnReference> =
        table.columns.map { ColumnReference(it.name, "NEW") } + table.columns.map { ColumnReference(it.name, "OLD") }

    private fun fireTriggers(
        table: Table,
        timing: Statement.TriggerTiming,
        event: Statement.TriggerEvent,
        oldRow: Row?,
        newRow: Row?,
        updatedColumns: Set<String> = emptySet(),
    ) {
        if (firingTriggers) return
        val triggers = catalog.triggersFor(table.name, timing, event)
        if (triggers.isEmpty()) return
        firingTriggers = true
        try {
            for (trigger in triggers) {
                if (trigger.columns != null && trigger.columns.none { it.lowercase() in updatedColumns }) continue
                val triggerContext = triggerContext(table, oldRow, newRow)
                val condition = trigger.condition
                if (condition != null && !context(triggerContext) { condition.evaluate() }.asPredicate(WHEN)) continue
                trigger.body.forEach { execute(it, triggerContext) }
            }
        } finally {
            firingTriggers = false
        }
    }

    private fun triggerContext(
        table: Table,
        oldRow: Row?,
        newRow: Row?,
    ): Context {
        val nulls = List(table.columns.size) { Value.Null }
        val values = (newRow?.values ?: nulls) + (oldRow?.values ?: nulls)
        return context(triggerSchema(table), Row(values))
    }

    private fun hasTriggers(
        table: Table,
        event: Statement.TriggerEvent,
    ): Boolean =
        catalog.triggersFor(table.name, Statement.TriggerTiming.BEFORE, event).isNotEmpty() ||
            catalog.triggersFor(table.name, Statement.TriggerTiming.AFTER, event).isNotEmpty()

    private fun dropTable(statement: Statement.DropTable): Query {
        val [name, ifExists] = statement
        val existing = catalog.tableOrNull(name)
        if (ifExists && existing == null) return Command("Table '$name' does not exist")
        val table = existing ?: catalog.table(name)
        val referencing = referencingForeignKeys(table).firstOrNull { [childTable, _] -> childTable.name != table.name }
        if (referencing != null) {
            fail("Cannot drop table '${table.name}': referenced by ${referencing.first.name}")
        }
        catalog.dropTable(name)
        return Command("Table '$name' dropped")
    }

    private fun dropIndex(statement: Statement.DropIndex): Query {
        val [name, ifExists] = statement
        if (ifExists && catalog.indexOrNull(name) == null) return Command("Index '$name' does not exist")
        catalog.dropIndex(name)
        return Command("Index '$name' dropped")
    }

    private fun insert(
        statement: Statement.Insert,
        outer: Context?,
    ): Query {
        val [tableName, columns, rows, query, onConflict, returning, replace] = statement
        val table = catalog.table(tableName)
        rejectDuplicateColumns(columns)
        val target = targetColumns(table, columns)
        val prepared =
            if (query != null) {
                prepareInsertSelect(table, target, query, outer)
            } else {
                rows.map { expressions -> prepareRow(table, target, expressions, outer) }
            }
        val schema = schemaOf(table, table.name)
        if (onConflict != null) return upsert(table, prepared, onConflict, returning, schema)
        returning?.let { validateReturning(schema, it) }
        val result = returning?.let { projectReturning(schema, it, prepared) }
        val message = result?.let { Rows(it.first, it.second.iterator()) } ?: Command("${prepared.size} row(s) inserted")
        if (!hasTriggers(table, Statement.TriggerEvent.INSERT)) {
            if (replace) {
                table.replaceAll(prepareReplace(table, prepared))
            } else {
                validateBatch(table, prepared, table.rows.toList())
                prepared.forEach(table::add)
            }
            return message
        }
        val backup = catalog.snapshot()
        try {
            if (replace) {
                val finalRows = prepareReplace(table, prepared)
                prepared.forEach { row ->
                    fireTriggers(table, Statement.TriggerTiming.BEFORE, Statement.TriggerEvent.INSERT, null, row)
                }
                table.replaceAll(finalRows)
                prepared.forEach { row ->
                    fireTriggers(table, Statement.TriggerTiming.AFTER, Statement.TriggerEvent.INSERT, null, row)
                }
            } else {
                validateBatch(table, prepared, table.rows.toList())
                for (row in prepared) {
                    fireTriggers(table, Statement.TriggerTiming.BEFORE, Statement.TriggerEvent.INSERT, null, row)
                    table.add(row)
                    fireTriggers(table, Statement.TriggerTiming.AFTER, Statement.TriggerEvent.INSERT, null, row)
                }
            }
        } catch (exception: RuntimeException) {
            catalog.restore(backup)
            throw exception
        }
        return message
    }

    private fun validateReturning(
        schema: List<ColumnReference>,
        returning: List<Statement.Item>,
    ) {
        returning.forEach { item ->
            if (item is Statement.Item.Expression) {
                validateFunctions(item.expression, allowAggregates = false)
                validateColumns(item.expression, schema, null)
            }
        }
    }

    private fun projectReturning(
        schema: List<ColumnReference>,
        returning: List<Statement.Item>,
        affected: List<Row>,
    ): Pair<List<String>, List<Row>> {
        val names = mutableListOf<String>()
        val projectors = mutableListOf<(Row) -> Value>()
        returning.forEach { item ->
            when (item) {
                is Statement.Item.Star -> {
                    schema.indices.forEach { index ->
                        names += schema[index].name
                        projectors += { row -> row.values[index] }
                    }
                }

                is Statement.Item.Expression -> {
                    names += item.alias ?: item.expression.label()
                    val expression = item.expression
                    projectors += { row ->
                        val rowContext = context(schema, row)
                        context(rowContext) { expression.evaluate() }
                    }
                }
            }
        }
        return names to affected.map { row -> Row(projectors.map { it(row) }) }
    }

    private fun upsert(
        table: Table,
        prepared: List<Row>,
        conflict: Statement.Conflict,
        returning: List<Statement.Item>?,
        schema: List<ColumnReference>,
    ): Query {
        val arbiters = arbiterIndexes(table)
        val targetIndexes =
            when (conflict) {
                is Statement.Conflict.Nothing -> {
                    if (conflict.columns.isEmpty()) arbiters else listOf(conflictTarget(table, conflict.columns))
                }

                is Statement.Conflict.Update -> {
                    listOf(conflictTarget(table, conflict.columns))
                }
            }
        val excludedSchema = schemaOf(table, "excluded")
        val excludedOuter = context(excludedSchema, Row(List(table.columns.size) { Value.Null }))
        var updateAssignments: List<Pair<Int, Expression>> = emptyList()
        var updateWhere: Expression? = null
        if (conflict is Statement.Conflict.Update) {
            if (table.name.equals("excluded", ignoreCase = true)) {
                throw Failure("Table name 'excluded' conflicts with the excluded pseudo-table in ON CONFLICT DO UPDATE")
            }
            updateAssignments = assignments(table, conflict.assignments)
            conflict.assignments.forEach { [_, value] ->
                validateFunctions(value, allowAggregates = false)
                validateColumns(value, schema, excludedOuter)
            }
            conflict.where?.let {
                validateFunctions(it, allowAggregates = false)
                validateColumns(it, schema, excludedOuter)
            }
            updateWhere = conflict.where
        }
        returning?.let { validateReturning(schema, it) }
        val working = table.rows.toMutableList()
        val affected = mutableListOf<Row>()
        val touched = mutableSetOf<Int>()
        var inserted = 0
        var updated = 0
        for (proposed in prepared) {
            validateNotNull(table, proposed)
            validateChecks(table, proposed)
            val conflictPosition = findConflict(working, proposed, targetIndexes)
            if (conflictPosition == null) {
                working.add(proposed)
                touched += working.lastIndex
                affected += proposed
                inserted++
            } else if (conflict is Statement.Conflict.Update) {
                val existing = working[conflictPosition]
                val combined = context(schema, existing, context(excludedSchema, proposed))
                val passes = updateWhere?.let { context(combined) { it.evaluate() }.asPredicate("WHERE") } ?: true
                if (passes) {
                    val values = existing.values.toMutableList()
                    updateAssignments.forEach { [index, expression] ->
                        val raw =
                            if (expression is Expression.DefaultValue) {
                                defaultValue(table.columns[index])
                            } else {
                                context(combined) { expression.evaluate() }
                            }
                        values[index] = coerce(raw, table.columns[index])
                    }
                    val newRow = Row(values)
                    checkReferencedColumnsUnchanged(table, existing, newRow)
                    validateNotNull(table, newRow)
                    validateChecks(table, newRow)
                    working[conflictPosition] = newRow
                    touched += conflictPosition
                    affected += newRow
                    updated++
                }
            }
        }
        validatePrimaryKey(table, working)
        validateUniques(table, working)
        touched.forEach { position -> validateForeignKeysChild(table, working[position], working) }
        val result = returning?.let { projectReturning(schema, it, affected) }
        table.replace(working)
        return result?.let { Rows(it.first, it.second.iterator()) }
            ?: Command("$inserted row(s) inserted, $updated row(s) updated")
    }

    private fun arbiterIndexes(table: Table): List<List<Int>> {
        val arbiters = mutableListOf<List<Int>>()
        primaryKeyColumns(table).takeIf { it.isNotEmpty() }?.let { primaryKey ->
            arbiters += primaryKey.map { columnIndex(table, it) }
        }
        uniqueColumnSets(table).forEach { set ->
            val indexes = set.map { columnIndex(table, it) }
            if (indexes.sorted() !in arbiters.map { it.sorted() }) arbiters += indexes
        }
        return arbiters
    }

    private fun conflictTarget(
        table: Table,
        columns: List<String>,
    ): List<Int> {
        rejectDuplicateColumns(columns)
        val indexes = columns.map { columnIndex(table, it) }
        if (arbiterIndexes(table).none { it.sorted() == indexes.sorted() }) {
            throw Failure(
                "ON CONFLICT target (${columns.joinToString(", ")}) does not match a primary key or unique constraint " +
                    "on table '${table.name}'",
            )
        }
        return indexes
    }

    private fun findConflict(
        working: List<Row>,
        proposed: Row,
        targetIndexes: List<List<Int>>,
    ): Int? {
        for (indexes in targetIndexes) {
            val proposedValues = indexes.map { proposed.values[it] }
            if (proposedValues.any { it is Value.Null }) continue
            val canonical = canonicalValues(proposedValues)
            val position = working.indexOfFirst { existing -> canonicalValues(indexes.map { existing.values[it] }) == canonical }
            if (position >= 0) return position
        }
        return null
    }

    private fun checkReferencedColumnsUnchanged(
        table: Table,
        oldRow: Row,
        newRow: Row,
    ) {
        referencingForeignKeys(table).forEach { [_, foreignKey] ->
            val indexes = foreignKey.referencedColumns.map { columnIndex(table, it) }
            val changed = indexes.firstOrNull { canonicalValue(oldRow.values[it]) != canonicalValue(newRow.values[it]) }
            if (changed != null) {
                throw Failure(
                    "Cannot update column '${table.columns[changed].name}' in ON CONFLICT DO UPDATE because it is referenced " +
                        "by a foreign key",
                )
            }
        }
    }

    private fun prepareReplace(
        table: Table,
        prepared: List<Row>,
    ): List<Row> {
        prepared.forEach { row ->
            validateNotNull(table, row)
            validateChecks(table, row)
        }
        val primaryKeyIndexes = primaryKeyColumns(table).map { columnIndex(table, it) }
        val uniqueIndexes = uniqueColumnSets(table).map { set -> set.map { columnIndex(table, it) } }
        val working = table.rows.toMutableList()
        val deleted = mutableListOf<Row>()
        for (incoming in prepared) {
            val conflicts =
                working.indices.filter { position ->
                    conflictsOn(working[position], incoming, primaryKeyIndexes, uniqueIndexes)
                }
            for (position in conflicts.sortedDescending()) {
                deleted += working.removeAt(position)
            }
            working += incoming
        }
        prepared.forEach { row -> validateForeignKeysChild(table, row, working) }
        validateReplacedParents(table, working, deleted)
        return working
    }

    private fun conflictsOn(
        existing: Row,
        incoming: Row,
        primaryKeyIndexes: List<Int>,
        uniqueIndexes: List<List<Int>>,
    ): Boolean {
        if (primaryKeyIndexes.isNotEmpty()) {
            val existingKey = primaryKeyIndexes.map { canonicalValue(existing.values[it]) }
            val incomingKey = primaryKeyIndexes.map { canonicalValue(incoming.values[it]) }
            if (existingKey == incomingKey) return true
        }
        return uniqueIndexes.any { indexes ->
            val existingKey = indexes.map { existing.values[it] }
            val incomingKey = indexes.map { incoming.values[it] }
            existingKey.none { it is Value.Null } &&
                incomingKey.none { it is Value.Null } &&
                existingKey.map(::canonicalValue) == incomingKey.map(::canonicalValue)
        }
    }

    private fun validateReplacedParents(
        table: Table,
        working: List<Row>,
        deleted: List<Row>,
    ) {
        if (deleted.isEmpty()) return
        for (deletedRow in deleted) {
            for ([childTable, foreignKey] in referencingForeignKeys(table)) {
                validateReplacedParent(table, childTable, foreignKey, working, deletedRow)
            }
        }
    }

    private fun validateReplacedParent(
        table: Table,
        childTable: Table,
        foreignKey: ForeignKey,
        working: List<Row>,
        deletedRow: Row,
    ) {
        val parentIndexes = foreignKey.referencedColumns.map { columnIndex(table, it) }
        val key = parentIndexes.map { deletedRow.values[it] }
        if (key.any { it is Value.Null }) return
        val canonicalKey = key.map(::canonicalValue)
        val preserved = working.any { row -> parentIndexes.map { canonicalValue(row.values[it]) } == canonicalKey }
        if (preserved) return
        val childRows =
            if (childTable.name.equals(table.name, ignoreCase = true)) working else childTable.rows
        val childIndexes = foreignKey.columns.map { columnIndex(childTable, it) }
        val referenced =
            childRows.any { row ->
                val values = childIndexes.map { row.values[it] }
                values.none { it is Value.Null } && values.map(::canonicalValue) == canonicalKey
            }
        if (referenced) {
            throw Failure(foreignKeyReferencedMessage(table, childTable, foreignKey, key))
        }
    }

    private fun rejectDuplicateColumns(columns: List<String>?) {
        if (columns == null) return
        val duplicate = columns.groupBy { it.lowercase() }.entries.firstOrNull { it.value.size > 1 }
        if (duplicate != null) throw Failure("Duplicate column: ${duplicate.value.first()}")
    }

    private fun targetColumns(
        table: Table,
        columns: List<String>?,
    ): List<Int> =
        columns?.map { name ->
            val index = table.columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
            if (index < 0) throw Failure(UNKNOWN_COLUMN_PREFIX + name)
            index
        } ?: table.columns.indices.toList()

    private fun prepareRow(
        table: Table,
        target: List<Int>,
        expressions: List<Expression>,
        outer: Context? = null,
    ): Row {
        if (expressions.size != target.size) {
            throw Failure("Expected ${target.size} values, got ${expressions.size}")
        }
        val values = MutableList<Value>(table.columns.size) { Value.Null }
        val provided = BooleanArray(table.columns.size)
        expressions.forEachIndexed { position, expression ->
            validateColumns(expression, emptyList(), outer)
            validateFunctions(expression, allowAggregates = false)
            val columnIndex = target[position]
            val column = table.columns[columnIndex]
            val raw =
                if (expression is Expression.DefaultValue) {
                    defaultValue(column)
                } else {
                    context(outer ?: emptyContext()) { expression.evaluate() }
                }
            values[columnIndex] = coerce(raw, column)
            provided[columnIndex] = true
        }
        table.columns.forEachIndexed { index, column ->
            if (!provided[index]) values[index] = defaultValue(column)
        }
        return Row(values)
    }

    private fun prepareInsertSelect(
        table: Table,
        target: List<Int>,
        query: Statement.Query,
        outer: Context? = null,
    ): List<Row> {
        val [names, sourceRows] = executeQuery(query, outer)
        if (names.size != target.size) {
            throw Failure("Expected ${target.size} values, got ${names.size}")
        }
        return sourceRows.map { sourceRow ->
            val values = MutableList<Value>(table.columns.size) { Value.Null }
            val provided = BooleanArray(table.columns.size)
            sourceRow.values.forEachIndexed { position, value ->
                val columnIndex = target[position]
                values[columnIndex] = coerce(value, table.columns[columnIndex])
                provided[columnIndex] = true
            }
            table.columns.forEachIndexed { index, column ->
                if (!provided[index]) values[index] = defaultValue(column)
            }
            Row(values)
        }
    }

    private fun defaultValue(column: Column): Value {
        val expression = column.default ?: return Value.Null
        validateFunctions(expression, allowAggregates = false)
        validateColumns(expression, emptyList(), null)
        return context(emptyContext()) { coerce(expression.evaluate(), column) }
    }

    private fun validateBatch(
        table: Table,
        newRows: List<Row>,
        baseRows: List<Row>,
    ) {
        newRows.forEach { row ->
            validateNotNull(table, row)
            validateChecks(table, row)
        }
        val combined = baseRows + newRows
        validatePrimaryKey(table, combined)
        validateUniques(table, combined)
        newRows.forEach { row -> validateForeignKeysChild(table, row, combined) }
    }

    private fun update(
        statement: Statement.Update,
        outer: Context?,
    ): Query {
        val [tableName, statementAssignments, where, alias, returning] = statement
        val table = catalog.table(tableName)
        val assignments = assignments(table, statementAssignments)
        val schema = schemaOf(table, alias ?: table.name)
        statementAssignments.forEach { [_, value] ->
            validateFunctions(value, allowAggregates = false)
            validateColumns(value, schema, outer)
        }
        where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema, outer)
        }
        val updatedColumns = statementAssignments.map { it.column.lowercase() }.toSet()
        val backup =
            if (hasTriggers(table, Statement.TriggerEvent.UPDATE)) catalog.snapshot() else null
        try {
            val original = table.rows.toList()
            val pending = LinkedHashMap<Int, Row>()
            for ([position, row] in original.withIndex()) {
                val rowContext = context(schema, row, outer)
                val matches =
                    where?.let { context(rowContext) { it.evaluate() }.asPredicate(WHERE) } ?: true
                if (!matches) continue
                val values = row.values.toMutableList()
                assignments.forEach { [index, expression] ->
                    val raw =
                        if (expression is Expression.DefaultValue) {
                            defaultValue(table.columns[index])
                        } else {
                            context(rowContext) { expression.evaluate() }
                        }
                    values[index] = coerce(raw, table.columns[index])
                }
                pending[position] = Row(values)
            }
            pending.values.forEach { row ->
                validateNotNull(table, row)
                validateChecks(table, row)
            }
            val finalRows = original.mapIndexed { index, row -> pending[index] ?: row }
            validatePrimaryKey(table, finalRows)
            validateUniques(table, finalRows)
            pending.values.forEach { row -> validateForeignKeysChild(table, row, finalRows) }
            val simulated = LinkedHashMap<String, Simulation>()
            simulated[table.name.lowercase()] = Simulation(table, original, finalRows.toMutableList())
            planUpdateParentActions(table, pending, simulated)
            validateSimulatedUpdates(simulated)
            pending.forEach { [position, newRow] ->
                fireTriggers(
                    table,
                    Statement.TriggerTiming.BEFORE,
                    Statement.TriggerEvent.UPDATE,
                    original[position],
                    newRow,
                    updatedColumns,
                )
            }
            val result =
                returning?.let {
                    validateReturning(schema, it)
                    val [_, _, simulatedRows] = simulated.getValue(table.name.lowercase())
                    projectReturning(schema, it, pending.keys.map { simulatedRows[it] })
                }
            applySimulatedUpdates(simulated)
            pending.forEach { [position, newRow] ->
                fireTriggers(
                    table,
                    Statement.TriggerTiming.AFTER,
                    Statement.TriggerEvent.UPDATE,
                    original[position],
                    newRow,
                    updatedColumns,
                )
            }
            return result?.let { Rows(it.first, it.second.iterator()) } ?: Command("${pending.size} row(s) updated")
        } catch (exception: RuntimeException) {
            backup?.let(catalog::restore)
            throw exception
        }
    }

    private fun assignments(
        table: Table,
        assignments: List<Statement.Assignment>,
    ): List<Pair<Int, Expression>> =
        assignments.map { [column, value] ->
            val index = table.columns.indexOfFirst { it.name.equals(column, ignoreCase = true) }
            if (index < 0) throw Failure(UNKNOWN_COLUMN_PREFIX + column)
            index to value
        }

    private fun planUpdateParentActions(
        table: Table,
        pending: Map<Int, Row>,
        simulated: MutableMap<String, Simulation>,
    ) {
        val queue = mutableListOf<Change>()
        val enqueued = mutableSetOf<String>()
        val mainSimulated = simulated.getValue(table.name.lowercase())
        pending.forEach { [position, newRow] ->
            enqueueReferencingChanges(
                table,
                mainSimulated.original[position],
                newRow,
                queue,
                enqueued,
            )
        }
        var index = 0
        while (index < queue.size) {
            processUpdateEvent(queue[index], simulated, queue, enqueued)
            index++
        }
    }

    private fun processUpdateEvent(
        event: Change,
        simulated: MutableMap<String, Simulation>,
        queue: MutableList<Change>,
        enqueued: MutableSet<String>,
    ) {
        referencingForeignKeys(event.parentTable)
            .filter { [_, foreignKey] -> equalIgnoreCaseList(foreignKey.referencedColumns, event.referencedColumns) }
            .forEach { [childTable, foreignKey] ->
                val simulation = getSimulated(childTable, simulated)
                val [_, _, simulationRows] = simulation
                val childIndexes = foreignKey.columns.map { columnIndex(childTable, it) }
                val referencing =
                    simulationRows.indices.filter { position ->
                        val values = childIndexes.map { simulationRows[position].values[it] }
                        values.none { it is Value.Null } && canonicalValues(values) == canonicalValues(event.oldValues)
                    }
                if (referencing.isNotEmpty()) {
                    applyUpdateAction(
                        event,
                        childTable,
                        foreignKey,
                        referencing,
                        simulation,
                        queue,
                        enqueued,
                    )
                }
            }
    }

    private fun applyUpdateAction(
        event: Change,
        childTable: Table,
        foreignKey: ForeignKey,
        referencing: List<Int>,
        simulation: Simulation,
        queue: MutableList<Change>,
        enqueued: MutableSet<String>,
    ) {
        val [parentTable, _, oldValues, newValues] = event
        val [_, _, simulationRows] = simulation
        when (foreignKey.onUpdate) {
            Statement.ReferentialAction.CASCADE -> {
                referencing.forEach { position ->
                    val oldRow = simulationRows[position]
                    val newRow = withForeignKeyValues(oldRow, childTable, foreignKey, newValues)
                    if (newRow != oldRow) {
                        simulationRows[position] = newRow
                        enqueueReferencingChanges(childTable, oldRow, newRow, queue, enqueued)
                    }
                }
            }

            Statement.ReferentialAction.SET_NULL -> {
                checkForeignKeyColumnsNullable(childTable, foreignKey)
                referencing.forEach { position ->
                    val oldRow = simulationRows[position]
                    val newRow =
                        withForeignKeyValues(oldRow, childTable, foreignKey) { Value.Null }
                    if (newRow != oldRow) {
                        simulationRows[position] = newRow
                        enqueueReferencingChanges(childTable, oldRow, newRow, queue, enqueued)
                    }
                }
            }

            Statement.ReferentialAction.SET_DEFAULT -> {
                referencing.forEach { position ->
                    val oldRow = simulationRows[position]
                    val newRow =
                        withForeignKeyValues(oldRow, childTable, foreignKey) { index ->
                            defaultValue(childTable.columns[index])
                        }
                    if (newRow != oldRow) {
                        simulationRows[position] = newRow
                        enqueueReferencingChanges(childTable, oldRow, newRow, queue, enqueued)
                    }
                }
            }

            Statement.ReferentialAction.NO_ACTION, Statement.ReferentialAction.RESTRICT -> {
                throw Failure(
                    foreignKeyReferencedMessage(parentTable, childTable, foreignKey, oldValues),
                )
            }
        }
    }

    private fun delete(
        statement: Statement.Delete,
        outer: Context?,
    ): Query {
        val [tableName, where, alias, returning] = statement
        val table = catalog.table(tableName)
        val schema = schemaOf(table, alias ?: table.name)
        where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema, outer)
        }
        val original = table.rows.toList()
        val targets =
            original.indices.filter { position ->
                where?.let {
                    context(context(schema, original[position], outer)) { it.evaluate() }.asPredicate(WHERE)
                } ?: true
            }
        if (targets.isEmpty() && returning == null) return Command("0 row(s) deleted")
        val backup =
            if (hasTriggers(table, Statement.TriggerEvent.DELETE)) catalog.snapshot() else null
        try {
            val simulated = LinkedHashMap<String, Simulation>()
            simulated[table.name.lowercase()] =
                Simulation(table, original, original.toMutableList())
            val deleted = mutableMapOf(table.name.lowercase() to targets.toMutableSet())
            planDeleteParentActions(table, targets.map { original[it] }, simulated, deleted)
            validateSimulatedAfterDelete(simulated, deleted)
            val result =
                returning?.let {
                    validateReturning(schema, it)
                    projectReturning(schema, it, targets.map { original[it] })
                }
            targets.forEach { position ->
                fireTriggers(
                    table,
                    Statement.TriggerTiming.BEFORE,
                    Statement.TriggerEvent.DELETE,
                    original[position],
                    null,
                )
            }
            applySimulatedUpdates(simulated, deleted)
            applySimulatedDeletes(simulated, deleted)
            targets.forEach { position ->
                fireTriggers(
                    table,
                    Statement.TriggerTiming.AFTER,
                    Statement.TriggerEvent.DELETE,
                    original[position],
                    null,
                )
            }
            return result?.let { Rows(it.first, it.second.iterator()) } ?: Command("${targets.size} row(s) deleted")
        } catch (exception: RuntimeException) {
            backup?.let(catalog::restore)
            throw exception
        }
    }

    private fun alter(statement: Statement.AlterTable): Query {
        val [alteredTableName, action] = statement
        val table = catalog.table(alteredTableName)
        when (action) {
            is Statement.Action.AddColumn -> {
                alterAddColumn(table, action.column)
            }

            is Statement.Action.DropColumn -> {
                val [columnName] = action
                val referencing =
                    referencingForeignKeys(table).firstOrNull { [_, foreignKey] ->
                        foreignKey.referencedColumns.any { it.equals(columnName, ignoreCase = true) }
                    }
                if (referencing != null) {
                    fail("Cannot drop column '$columnName': referenced by ${referencing.first.name}")
                }
                if (!catalog.dropColumn(table.name, columnName)) {
                    throw Failure(UNKNOWN_COLUMN_PREFIX + columnName)
                }
            }

            is Statement.Action.AddConstraint -> {
                alterAddConstraint(table, action.constraint)
            }

            is Statement.Action.DropConstraint -> {
                catalog.dropConstraint(action.name)
            }

            is Statement.Action.SetDefault -> {
                alterSetDefault(table, action)
            }

            is Statement.Action.RenameTable -> {
                catalog.renameTable(table.name, action.name)
            }

            is Statement.Action.RenameColumn -> {
                val [columnName, newName] = action
                if (!catalog.renameColumn(table.name, columnName, newName)) {
                    throw Failure(UNKNOWN_COLUMN_PREFIX + columnName)
                }
            }
        }
        return Command("Table '$alteredTableName' altered")
    }

    private fun alterAddColumn(
        table: Table,
        statementColumn: Statement.Column,
    ) {
        val [column, named] = convertColumn(statementColumn, table.name, null)
        val schema = schemaOf(table, table.name) + ColumnReference(column.name, table.name)
        column.check?.let { validateCheckExpression(it, schema) }
        column.default?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, emptyList(), null)
        }
        if (named.any { it is Statement.TableConstraint.PrimaryKey } && table.primaryKeyColumns != null) {
            throw Failure("Multiple primary keys in table ${table.name}")
        }
        val fill = defaultValue(column)
        if (table.rows.isNotEmpty()) {
            validateAddedColumn(table, column, fill, named)
        }
        catalog.addColumn(table.name, column, fill)
        named.forEach { catalog.addConstraint(table.name, it) }
    }

    private fun validateAddedColumn(
        table: Table,
        column: Column,
        fill: Value,
        named: List<Statement.TableConstraint>,
    ) {
        val [name, _, notNull, unique, primaryKey, _, check, references] = column
        val primaryKeyAdded =
            primaryKey || named.any { it is Statement.TableConstraint.PrimaryKey }
        if ((notNull || primaryKeyAdded) && fill is Value.Null) {
            fail(COLUMN_MUST_NOT_BE_NULL_PREFIX + name + COLUMN_MUST_NOT_BE_NULL_SUFFIX)
        }
        if (table.rows.size > 1 && fill !is Value.Null) {
            if (primaryKeyAdded) fail("Duplicate primary key value: $fill")
            if (unique) fail("Duplicate value for UNIQUE column '$name': $fill")
        }
        check?.let { expression ->
            val schema = schemaOf(table, table.name) + ColumnReference(name, table.name)
            table.rows.forEach { row ->
                val hypothetical = Row(row.values + fill)
                val result = context(context(schema, hypothetical)) { expression.evaluate() }
                if (result.asBooleanOrNull(CHECK) == false) fail("CHECK constraint violated")
            }
        }
        references?.let { reference ->
            validateAddedColumnForeignKey(table, column, reference, fill)
        }
    }

    private fun validateAddedColumnForeignKey(
        table: Table,
        column: Column,
        reference: ForeignKey,
        fill: Value,
    ) {
        val [_, referencedTable, referencedColumns] = reference
        if (fill is Value.Null) return
        val parentRows =
            if (referencedTable.equals(table.name, ignoreCase = true)) {
                table.rows.map { Row(it.values + fill) }
            } else {
                catalog.table(referencedTable).rows
            }
        val parent =
            if (referencedTable.equals(table.name, ignoreCase = true)) table else catalog.table(referencedTable)
        val referencedIndexes = referencedColumns.map { columnIndex(parent, it) }
        val exists = parentRows.any { row -> referencedIndexes.map { row.values[it] } == listOf(fill) }
        if (!exists) throw Failure("Foreign key violation: ${column.name} = $fill")
    }

    private fun alterAddConstraint(
        table: Table,
        constraint: Statement.TableConstraint,
    ) {
        when (constraint) {
            is Statement.TableConstraint.PrimaryKey -> {
                constraint.columns.forEach { columnIndex(table, it) }
            }

            is Statement.TableConstraint.Unique -> {
                constraint.columns.forEach { columnIndex(table, it) }
            }

            is Statement.TableConstraint.Check -> {
                validateCheckExpression(constraint.expression, schemaOf(table, table.name))
            }

            is Statement.TableConstraint.ForeignKey -> {
                val [columns, _, referencedColumns] = constraint
                columns.forEach { columnIndex(table, it) }
                if (columns.size != referencedColumns.size) {
                    throw Failure("Foreign key columns and referenced columns must have the same number of columns")
                }
            }
        }
        catalog.addConstraint(table.name, constraint)
    }

    private fun alterSetDefault(
        table: Table,
        action: Statement.Action.SetDefault,
    ) {
        val [column, expression] = action
        columnIndex(table, column)
        expression?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, emptyList(), null)
        }
        catalog.setDefault(table.name, column, expression)
    }

    private fun createView(statement: Statement.CreateView): Query {
        val [name, query, columns, ifNotExists] = statement
        if (ifNotExists && (catalog.tableOrNull(name) != null || catalog.viewOrNull(name) != null)) {
            return Command("View '$name' already exists")
        }
        val [names, _] = executeQuery(query, null)
        if (columns != null && columns.size != names.size) {
            throw Failure(viewArityMessage(name, columns.size, names.size))
        }
        catalog.createView(name, query, columns)
        return Command("View '$name' created")
    }

    private fun dropView(statement: Statement.DropView): Query {
        val [name, ifExists] = statement
        if (ifExists && catalog.viewOrNull(name) == null) return Command("View '$name' does not exist")
        catalog.dropView(name)
        return Command("View '$name' dropped")
    }

    private fun viewArityMessage(
        name: String,
        viewColumns: Int,
        queryColumns: Int,
    ): String = "View '$name' has $viewColumns column(s) but produces $queryColumns result column(s)"

    private fun begin(): Query {
        if (transaction != null) throw Failure("Transaction already in progress")
        transaction = catalog.snapshot()
        savepoints.clear()
        return Command("Transaction started")
    }

    private fun commit(): Query {
        if (transaction == null) throw Failure(NO_TRANSACTION_IN_PROGRESS)
        transaction = null
        savepoints.clear()
        return Command("Transaction committed")
    }

    private fun rollback(): Query {
        val state = transaction ?: throw Failure(NO_TRANSACTION_IN_PROGRESS)
        catalog.restore(state)
        transaction = null
        savepoints.clear()
        return Command("Transaction rolled back")
    }

    private fun savepoint(name: String): Query {
        if (transaction == null) throw Failure(NO_TRANSACTION_IN_PROGRESS)
        savepoints.keys.firstOrNull { it.equals(name, ignoreCase = true) }?.let { savepoints.remove(it) }
        savepoints[name] = catalog.snapshot()
        return Command("Savepoint '$name' created")
    }

    private fun releaseSavepoint(name: String): Query {
        if (transaction == null) throw Failure(NO_TRANSACTION_IN_PROGRESS)
        val keys = savepoints.keys.toList()
        val index = keys.indexOfFirst { it.equals(name, ignoreCase = true) }
        if (index < 0) throw Failure(UNKNOWN_SAVEPOINT_PREFIX + name)
        keys.drop(index).forEach { savepoints.remove(it) }
        return Command("Savepoint '$name' released")
    }

    private fun rollbackToSavepoint(name: String): Query {
        if (transaction == null) fail(NO_TRANSACTION_IN_PROGRESS)
        val keys = savepoints.keys.toList()
        val index = keys.indexOfFirst { it.equals(name, ignoreCase = true) }
        if (index < 0) fail(UNKNOWN_SAVEPOINT_PREFIX + name)
        val state = savepoints[keys[index]] ?: fail(UNKNOWN_SAVEPOINT_PREFIX + name)
        catalog.restore(state)
        keys.drop(index + 1).forEach { savepoints.remove(it) }
        return Command("Rolled back to savepoint '$name'")
    }

    private fun validateNotNull(
        table: Table,
        row: Row,
    ) {
        val primaryKey = primaryKeyColumns(table).map { it.lowercase() }.toSet()
        table.columns.forEachIndexed { index, [name, _, notNull] ->
            val required = notNull || name.lowercase() in primaryKey
            if (required && row.values[index] is Value.Null) {
                throw Failure(COLUMN_MUST_NOT_BE_NULL_PREFIX + name + COLUMN_MUST_NOT_BE_NULL_SUFFIX)
            }
        }
    }

    private fun validateChecks(
        table: Table,
        row: Row,
    ) {
        if (table.checks.isEmpty()) return
        val schema = schemaOf(table, table.name)
        val rowContext = context(schema, row)
        table.checks.forEach { expression ->
            validateCheckExpression(expression, schema)
            val result = context(rowContext) { expression.evaluate() }
            if (result.asBooleanOrNull(CHECK) == false) throw Failure("CHECK constraint violated")
        }
    }

    private fun validateCheckExpression(
        expression: Expression,
        schema: List<ColumnReference>,
    ) {
        validateFunctions(expression, allowAggregates = false)
        if (containsSubquery(expression)) {
            throw Failure("Subqueries are not allowed in CHECK constraints")
        }
        validateColumns(expression, schema, null)
    }

    private fun validatePrimaryKey(
        table: Table,
        rows: List<Row>,
    ) {
        val names = primaryKeyColumns(table)
        if (names.isEmpty()) return
        val indexes = names.map { columnIndex(table, it) }
        val seen = mutableSetOf<List<Value>>()
        rows.forEach { row ->
            val values = indexes.map { row.values[it] }
            if (!seen.add(values.map(::canonicalValue))) {
                throw Failure("Duplicate primary key value: ${values.joinToString(", ")}")
            }
        }
    }

    private fun validateUniques(
        table: Table,
        rows: List<Row>,
    ) {
        uniqueColumnSets(table).forEach { set ->
            val indexes = set.map { columnIndex(table, it) }
            val seen = mutableSetOf<List<Value>>()
            rows.forEach { row ->
                val values = indexes.map { row.values[it] }
                if (values.none { it is Value.Null } && !seen.add(values.map(::canonicalValue))) {
                    throw Failure(uniqueMessage(set, values))
                }
            }
        }
    }

    private fun uniqueMessage(
        set: List<String>,
        values: List<Value>,
    ): String =
        if (set.size == 1) {
            "Duplicate value for UNIQUE column '${set.single()}': ${values.single()}"
        } else {
            "Duplicate value for UNIQUE columns (${set.joinToString(", ")}): ${values.joinToString(", ")}"
        }

    private fun validateForeignKeysChild(
        table: Table,
        row: Row,
        selfParentRows: List<Row>,
    ) {
        validateForeignKeysChild(table, row) { [_, referencedTable] ->
            if (referencedTable.equals(table.name, ignoreCase = true)) {
                selfParentRows
            } else {
                catalog.table(referencedTable).rows
            }
        }
    }

    private fun validateForeignKeysChild(
        table: Table,
        row: Row,
        parentRowsFor: (ForeignKey) -> List<Row>,
    ) {
        foreignKeys(table).forEach { foreignKey ->
            validateForeignKeyChild(table, row, foreignKey, parentRowsFor(foreignKey))
        }
    }

    private fun validateForeignKeyChild(
        table: Table,
        row: Row,
        foreignKey: ForeignKey,
        parentRows: List<Row>,
    ) {
        val childIndexes = foreignKey.columns.map { columnIndex(table, it) }
        val childValues = childIndexes.map { row.values[it] }
        if (childValues.any { it is Value.Null }) return
        val parentTable =
            if (foreignKey.referencedTable.equals(table.name, ignoreCase = true)) table else catalog.table(foreignKey.referencedTable)
        val referencedIndexes = foreignKey.referencedColumns.map { columnIndex(parentTable, it) }
        val canonicalChild = childValues.map(::canonicalValue)
        val exists =
            parentRows.any { parentRow ->
                referencedIndexes.map { canonicalValue(parentRow.values[it]) } == canonicalChild
            }
        if (!exists) throw Failure(foreignKeyViolationMessage(foreignKey, childValues))
    }

    private fun foreignKeyViolationMessage(
        foreignKey: ForeignKey,
        values: List<Value>,
    ): String =
        "Foreign key violation: " +
            foreignKey.columns.zip(values).joinToString(", ") { [column, value] -> "$column = $value" }

    private fun foreignKeyReferencedMessage(
        parentTable: Table,
        childTable: Table,
        foreignKey: ForeignKey,
        keyValues: List<Value>,
    ): String {
        val [columns, _, referencedColumns] = foreignKey
        return "Foreign key violation: ${parentTable.name}.${referencedColumns.joinToString(", ")} = " +
            "${keyValues.joinToString(", ")} is referenced by ${childTable.name}.${columns.joinToString(", ")}"
    }

    private fun primaryKeyColumns(table: Table): List<String> {
        val fromTable = table.primaryKeyColumns ?: emptyList()
        val fromColumns = table.columns.filter { it.primaryKey }.map { it.name }
        return (fromTable + fromColumns).distinctBy { it.lowercase() }
    }

    private fun uniqueColumnSets(table: Table): List<List<String>> {
        val fromIndexes =
            catalog
                .indexes()
                .filter { it.unique && it.table.equals(table.name, ignoreCase = true) }
                .map { it.columns }
        val sets = table.uniqueSets + table.columns.filter { it.unique }.map { listOf(it.name) } + fromIndexes
        return sets.distinctBy { set -> set.map { it.lowercase() }.sorted().joinToString(" ") }
    }

    private fun foreignKeys(table: Table): List<ForeignKey> {
        val fromColumns =
            table.columns.mapNotNull { [name, _, _, _, _, _, _, references] ->
                references?.copy(columns = listOf(name))
            }
        val all = table.foreignKeys + fromColumns
        return all.distinctBy { [columns, referencedTable, referencedColumns, onDelete, onUpdate, _] ->
            listOf(
                columns.joinToString(",") { it.lowercase() },
                referencedTable.lowercase(),
                referencedColumns.joinToString(",") { it.lowercase() },
                onDelete.name,
                onUpdate.name,
            ).joinToString("|")
        }
    }

    private fun columnIndex(
        table: Table,
        name: String,
    ): Int {
        val index = table.columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (index < 0) throw Failure(UNKNOWN_COLUMN_PREFIX + name)
        return index
    }

    private fun canonicalValue(value: Value): Value =
        when (value) {
            is Value.Integer -> Value.Decimal(BigDecimal.valueOf(value.value))
            is Value.Real -> Value.Decimal(BigDecimal.valueOf(value.value))
            else -> value
        }

    private fun canonicalValues(values: List<Value>): List<Value> = values.map(::canonicalValue)

    private fun getSimulated(
        table: Table,
        simulated: MutableMap<String, Simulation>,
    ): Simulation {
        val key = table.name.lowercase()
        val existing = simulated[key]
        if (existing != null) return existing
        val created = Simulation(table, table.rows.toList(), table.rows.toMutableList())
        simulated[key] = created
        return created
    }

    private fun enqueueReferencingChanges(
        parentTable: Table,
        oldRow: Row,
        newRow: Row,
        queue: MutableList<Change>,
        enqueued: MutableSet<String>,
    ) {
        referencingForeignKeys(parentTable).forEach { [_, foreignKey] ->
            val [_, _, referencedColumns, _, _, _] = foreignKey
            val indexes = referencedColumns.map { columnIndex(parentTable, it) }
            val oldValues = indexes.map { oldRow.values[it] }
            val newValues = indexes.map { newRow.values[it] }
            if (canonicalValues(oldValues) != canonicalValues(newValues)) {
                enqueueKeyChange(Change(parentTable, referencedColumns, oldValues, newValues), queue, enqueued)
            }
        }
    }

    private fun enqueueKeyChange(
        change: Change,
        queue: MutableList<Change>,
        enqueued: MutableSet<String>,
    ) {
        val key =
            listOf(
                change.parentTable.name.lowercase(),
                change.referencedColumns.joinToString(",") { it.lowercase() },
                change.oldValues.joinToString(",") { canonicalValue(it).toString() },
                change.newValues.joinToString(",") { canonicalValue(it).toString() },
            ).joinToString("|")
        if (enqueued.add(key)) queue += change
    }

    private fun referencingForeignKeys(parentTable: Table): List<Pair<Table, ForeignKey>> =
        catalog.tables().flatMap { child ->
            foreignKeys(child)
                .filter { it.referencedTable.equals(parentTable.name, ignoreCase = true) }
                .map { child to it }
        }

    private fun equalIgnoreCaseList(
        left: List<String>,
        right: List<String>,
    ): Boolean = left.size == right.size && left.zip(right).all { [a, b] -> a.equals(b, ignoreCase = true) }

    private fun validateSimulatedUpdates(simulated: Map<String, Simulation>) {
        simulated.values.forEach { [table, original, rows] ->
            val changed = rows.indices.filter { rows[it] != original[it] }
            if (changed.isNotEmpty()) {
                validatePrimaryKey(table, rows)
                validateUniques(table, rows)
                changed.forEach { position ->
                    validateNotNull(table, rows[position])
                    validateChecks(table, rows[position])
                }
                changed.forEach { position ->
                    validateForeignKeysChild(table, rows[position]) { [_, referencedTable] ->
                        simulated[referencedTable.lowercase()]?.rows ?: catalog.table(referencedTable).rows
                    }
                }
            }
        }
    }

    private fun applySimulatedUpdates(
        simulated: Map<String, Simulation>,
        deleted: Map<String, Set<Int>> = emptyMap(),
    ) {
        simulated.values.forEach { [table, original, rows] ->
            val positions = deleted[table.name.lowercase()].orEmpty()
            rows.indices
                .filter { rows[it] != original[it] && it !in positions }
                .forEach { position -> table.update(position, rows[position]) }
        }
    }

    private fun applySimulatedDeletes(
        simulated: Map<String, Simulation>,
        deleted: Map<String, Set<Int>>,
    ) {
        deleted.forEach { [key, positions] ->
            val simulation = simulated[key]
            if (simulation != null && positions.isNotEmpty()) {
                val [table, original, _] = simulation
                val deletedRows = positions.map { original[it] }.toSet()
                table.delete { it in deletedRows }
            }
        }
    }

    private fun planDeleteParentActions(
        table: Table,
        deletedRows: List<Row>,
        simulated: MutableMap<String, Simulation>,
        deleted: MutableMap<String, MutableSet<Int>>,
    ) {
        val queue = mutableListOf(table to deletedRows)
        var index = 0
        while (index < queue.size) {
            val [parentTable, parentRows] = queue[index]
            index++
            processDeleteBatch(parentTable, parentRows, simulated, deleted, queue)
        }
    }

    private fun processDeleteBatch(
        parentTable: Table,
        parentRows: List<Row>,
        simulated: MutableMap<String, Simulation>,
        deleted: MutableMap<String, MutableSet<Int>>,
        queue: MutableList<Pair<Table, List<Row>>>,
    ) {
        referencingForeignKeys(parentTable).forEach { [childTable, foreignKey] ->
            val parentIndexes = foreignKey.referencedColumns.map { columnIndex(parentTable, it) }
            val deletedKeys = parentRows.map { row -> parentIndexes.map { row.values[it] } }
            val simulation = getSimulated(childTable, simulated)
            val [_, _, simulationRows] = simulation
            val childIndexes = foreignKey.columns.map { columnIndex(childTable, it) }
            val alreadyDeleted = deleted[childTable.name.lowercase()].orEmpty()
            val referencing =
                simulationRows.indices.filter { position ->
                    position !in alreadyDeleted &&
                        childIndexes.map { simulationRows[position].values[it] }.let { values ->
                            values.none { it is Value.Null } &&
                                deletedKeys.any { canonicalValues(it) == canonicalValues(values) }
                        }
                }
            if (referencing.isNotEmpty()) {
                applyDeleteAction(
                    parentTable,
                    childTable,
                    foreignKey,
                    deletedKeys,
                    referencing,
                    simulation,
                    deleted,
                    queue,
                )
            }
        }
    }

    private fun applyDeleteAction(
        parentTable: Table,
        childTable: Table,
        foreignKey: ForeignKey,
        deletedKeys: List<List<Value>>,
        referencing: List<Int>,
        simulation: Simulation,
        deleted: MutableMap<String, MutableSet<Int>>,
        queue: MutableList<Pair<Table, List<Row>>>,
    ) {
        val [_, _, simulationRows] = simulation
        when (foreignKey.onDelete) {
            Statement.ReferentialAction.CASCADE -> {
                val positions = deleted.getOrPut(childTable.name.lowercase()) { mutableSetOf() }
                val newlyDeleted = referencing.filter { positions.add(it) }
                if (newlyDeleted.isNotEmpty()) {
                    queue += childTable to newlyDeleted.map { simulationRows[it] }
                }
            }

            Statement.ReferentialAction.SET_NULL -> {
                checkForeignKeyColumnsNullable(childTable, foreignKey)
                referencing.forEach { position ->
                    simulationRows[position] =
                        withForeignKeyValues(simulationRows[position], childTable, foreignKey) {
                            Value.Null
                        }
                }
            }

            Statement.ReferentialAction.SET_DEFAULT -> {
                referencing.forEach { position ->
                    simulationRows[position] =
                        withForeignKeyValues(simulationRows[position], childTable, foreignKey) { index ->
                            defaultValue(childTable.columns[index])
                        }
                }
            }

            Statement.ReferentialAction.NO_ACTION, Statement.ReferentialAction.RESTRICT -> {
                val childIndexes = foreignKey.columns.map { columnIndex(childTable, it) }
                val key =
                    referencing.firstNotNullOfOrNull { position ->
                        deletedKeys.firstOrNull { deletedKey ->
                            canonicalValues(deletedKey) ==
                                canonicalValues(childIndexes.map { simulationRows[position].values[it] })
                        }
                    } ?: deletedKeys.first()
                throw Failure(foreignKeyReferencedMessage(parentTable, childTable, foreignKey, key))
            }
        }
    }

    private fun validateSimulatedAfterDelete(
        simulated: Map<String, Simulation>,
        deleted: Map<String, Set<Int>>,
    ) {
        val finalRows =
            simulated.mapValues { [key, simulation] ->
                val positions = deleted[key].orEmpty()
                simulation.rows.filterIndexed { index, _ -> index !in positions }
            }
        simulated.values.forEach { [table, original, rows] ->
            val positions = deleted[table.name.lowercase()].orEmpty()
            val changed =
                rows.indices.filter { rows[it] != original[it] && it !in positions }
            if (changed.isNotEmpty()) {
                validatePrimaryKey(table, finalRows.getValue(table.name.lowercase()))
                validateUniques(table, finalRows.getValue(table.name.lowercase()))
                changed.forEach { position ->
                    validateNotNull(table, rows[position])
                    validateChecks(table, rows[position])
                    validateForeignKeysChild(table, rows[position]) { [_, referencedTable] ->
                        finalRows[referencedTable.lowercase()] ?: catalog.table(referencedTable).rows
                    }
                }
            }
        }
    }

    private fun checkForeignKeyColumnsNullable(
        childTable: Table,
        foreignKey: ForeignKey,
    ) {
        val primaryKey = primaryKeyColumns(childTable).map { it.lowercase() }.toSet()
        foreignKey.columns.forEach { name ->
            val [columnName, _, notNull] = childTable.columns[columnIndex(childTable, name)]
            if (notNull || columnName.lowercase() in primaryKey) {
                throw Failure(COLUMN_MUST_NOT_BE_NULL_PREFIX + columnName + COLUMN_MUST_NOT_BE_NULL_SUFFIX)
            }
        }
    }

    private fun withForeignKeyValues(
        row: Row,
        childTable: Table,
        foreignKey: ForeignKey,
        transform: (Int) -> Value,
    ): Row {
        val values = row.values.toMutableList()
        foreignKey.columns.forEach { name ->
            val index = columnIndex(childTable, name)
            values[index] = transform(index)
        }
        return Row(values)
    }

    private fun withForeignKeyValues(
        row: Row,
        childTable: Table,
        foreignKey: ForeignKey,
        valuesToSet: List<Value>,
    ): Row {
        val values = row.values.toMutableList()
        foreignKey.columns.forEachIndexed { offset, name ->
            val index = columnIndex(childTable, name)
            values[index] = coerce(valuesToSet[offset], childTable.columns[index])
        }
        return Row(values)
    }

    private fun expects(
        column: Column,
        value: Value,
        cause: Throwable? = null,
    ): Nothing {
        val [name, type] = column
        throw Failure("Column '$name' expects $type, got $value", cause = cause)
    }

    private fun coerce(
        value: Value,
        column: Column,
    ): Value {
        if (value is Value.Null) return value
        return when (val type = column.type) {
            Type.INTEGER -> coerceInteger(value, column)
            Type.REAL -> coerceReal(value, column)
            is Type.DECIMAL -> coerceDecimal(value, column, type)
            Type.TEXT -> value as? Value.Text ?: expects(column, value)
            is Type.VARCHAR -> value as? Value.Text ?: expects(column, value)
            is Type.CHARACTER -> value as? Value.Text ?: expects(column, value)
            Type.BOOLEAN -> value as? Value.Boolean ?: expects(column, value)
            Type.DATE -> coerceDate(value, column)
            Type.TIME -> coerceTime(value, column)
            Type.TIMESTAMP -> coerceTimestamp(value, column)
        }
    }

    private fun coerceInteger(
        value: Value,
        column: Column,
    ): Value =
        when (value) {
            is Value.Integer -> {
                value
            }

            is Value.Decimal -> {
                try {
                    Value.Integer(value.value.toBigIntegerExact().longValueExact())
                } catch (exception: ArithmeticException) {
                    expects(column, value, cause = exception)
                }
            }

            is Value.Text -> {
                value.value
                    .trim()
                    .toLongOrNull()
                    ?.let { Value.Integer(it) }
                    ?: expects(column, value)
            }

            else -> {
                expects(column, value)
            }
        }

    private fun coerceReal(
        value: Value,
        column: Column,
    ): Value =
        when (value) {
            is Value.Real -> {
                value
            }

            is Value.Integer -> {
                Value.Real(value.value.toDouble())
            }

            is Value.Decimal -> {
                Value.Real(value.value.toDouble())
            }

            is Value.Text -> {
                value.value
                    .trim()
                    .toDoubleOrNull()
                    ?.let { Value.Real(it) }
                    ?: expects(column, value)
            }

            else -> {
                expects(column, value)
            }
        }

    private fun coerceDecimal(
        value: Value,
        column: Column,
        type: Type.DECIMAL,
    ): Value {
        val [precision, scale] = type
        val decimal =
            when (value) {
                is Value.Integer -> {
                    BigDecimal.valueOf(value.value)
                }

                is Value.Decimal -> {
                    value.value
                }

                is Value.Text -> {
                    try {
                        BigDecimal(value.value.trim())
                    } catch (exception: NumberFormatException) {
                        expects(column, value, cause = exception)
                    }
                }

                else -> {
                    expects(column, value)
                }
            }
        val scaled = decimal.setScale(scale, RoundingMode.HALF_UP)
        val integerDigits =
            if (scaled.abs() < BigDecimal.ONE) {
                0
            } else {
                scaled
                    .abs()
                    .toBigInteger()
                    .toString()
                    .length
            }
        if (integerDigits > precision - scale) expects(column, value)
        return Value.Decimal(scaled)
    }

    private fun coerceDate(
        value: Value,
        column: Column,
    ): Value =
        when (value) {
            is Value.Date -> {
                value
            }

            is Value.Text -> {
                try {
                    Value.Date(LocalDate.parse(value.value.trim()))
                } catch (exception: IllegalArgumentException) {
                    expects(column, value, cause = exception)
                }
            }

            else -> {
                expects(column, value)
            }
        }

    private fun coerceTime(
        value: Value,
        column: Column,
    ): Value =
        when (value) {
            is Value.Time -> {
                value
            }

            is Value.Text -> {
                try {
                    Value.Time(LocalTime.parse(value.value.trim()))
                } catch (exception: IllegalArgumentException) {
                    expects(column, value, cause = exception)
                }
            }

            else -> {
                expects(column, value)
            }
        }

    private fun coerceTimestamp(
        value: Value,
        column: Column,
    ): Value =
        when (value) {
            is Value.Timestamp -> {
                value
            }

            is Value.Text -> {
                val text = value.value.trim()
                val normalized =
                    if (text.contains(' ') && !text.contains('T')) text.replaceFirst(' ', 'T') else text
                try {
                    Value.Timestamp(LocalDateTime.parse(normalized))
                } catch (exception: IllegalArgumentException) {
                    expects(column, value, cause = exception)
                }
            }

            else -> {
                expects(column, value)
            }
        }

    private fun executeSelect(
        select: Statement.Select,
        outer: Context?,
    ): Pair<List<String>, List<Row>> {
        val [schema, sourceRows] = joinedSource(select.from, select.joins, outer, select.where)
        val names = mutableListOf<String>()
        val projectors = mutableListOf<(Context) -> Value>()
        select.projection.forEach { item ->
            when (item) {
                Statement.Item.Star -> {
                    if (select.from == null) fail("Cannot use * without FROM")
                    schema.forEachIndexed { index, ref ->
                        names += ref.name
                        projectors += { rowContext -> rowContext.row.values[index] }
                    }
                }

                is Statement.Item.Expression -> {
                    val [projectionExpression, alias] = item
                    names += alias ?: projectionExpression.label()
                    projectors += { rowContext -> context(rowContext) { projectionExpression.evaluate() } }
                }
            }
        }
        validateSelect(select, schema, names, outer)
        val filtered =
            sourceRows.filter { row ->
                select.where?.let {
                    context(context(schema, row, outer)) { it.evaluate() }.asPredicate(WHERE)
                } ?: true
            }
        val aggregated =
            select.groupBy.isNotEmpty() ||
                select.having != null ||
                select.projection.any { it is Statement.Item.Expression && containsAggregate(it.expression) } ||
                select.orderBy.any { containsAggregate(it.expression) }
        val rows =
            if (aggregated) {
                aggregateRows(select, schema, filtered, names, outer)
            } else {
                projectRows(select, schema, filtered, names, projectors, outer)
            }
        return names to rows
    }

    private fun validateSelect(
        statement: Statement.Select,
        schema: List<ColumnReference>,
        names: List<String>,
        outer: Context?,
    ) {
        val [projection, _, _, where, groupBy, orderBy, _, _, having] = statement
        val orderSchema = names.map { ColumnReference(it) } + schema
        projection.filterIsInstance<Statement.Item.Expression>().forEach { [expression, _] ->
            validateFunctions(expression)
            validateColumns(expression, schema, outer)
        }
        where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema, outer)
        }
        groupBy.forEach {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema, outer)
        }
        having?.let {
            validateFunctions(it)
            val namesContext = Context(names.map { column -> ColumnReference(column) }, Row(List(names.size) { Value.Null }), outer, runner)
            validateColumns(it, schema, namesContext)
        }
        orderBy.forEach { [expression, _] ->
            validateFunctions(expression)
            validateColumns(expression, orderSchema, outer)
        }
    }

    private fun projectRows(
        select: Statement.Select,
        schema: List<ColumnReference>,
        rows: List<Row>,
        names: List<String>,
        projectors: List<(Context) -> Value>,
        outer: Context?,
    ): List<Row> {
        val [_, _, _, _, _, orderBy, limit, distinct, _, offset] = select
        val projected =
            rows.map { row ->
                val rowContext = context(schema, row, outer)
                Row(projectors.map { it(rowContext) }) to row
            }
        val distinctProjected = if (distinct) distinctProjected(projected) else projected
        if (orderBy.isEmpty()) {
            return takeLimit(distinctProjected.map { it.first }, limit, offset)
        }
        val keyed =
            distinctProjected.map { [projectedRow, sourceRow] ->
                val orderRowContext = orderContext(names, projectedRow, schema, sourceRow, outer)
                projectedRow to
                    orderBy.map { item ->
                        orderValue(item.expression, projectedRow) { context(orderRowContext) { item.expression.evaluate() } }
                    }
            }
        val sorted = keyed.sortedWith { a, b -> compareKeys(a.second, b.second, orderBy) }
        return takeLimit(sorted.map { it.first }, limit, offset)
    }

    private fun distinctProjected(projected: List<Pair<Row, Row>>): List<Pair<Row, Row>> {
        val seen = mutableSetOf<Row>()
        return projected.filter { seen.add(it.first) }
    }

    private fun aggregateRows(
        statement: Statement.Select,
        schema: List<ColumnReference>,
        rows: List<Row>,
        names: List<String>,
        outer: Context?,
    ): List<Row> {
        val expressions = mutableListOf<Expression>()
        statement.projection.forEach { item ->
            when (item) {
                is Statement.Item.Expression -> {
                    expressions += item.expression
                }

                Statement.Item.Star -> {
                    expressions += schema.map { Expression.Column(it.name, it.qualifier) }
                }
            }
        }
        expressions.forEach { validateGrouped(it, statement.groupBy) }
        statement.having?.let { validateGrouped(it, statement.groupBy, names.toSet()) }
        val extremal = singleExtremalFunction(expressions, statement.having, statement.orderBy)
        val groups = LinkedHashMap<List<Value>, MutableList<Row>>()
        if (statement.groupBy.isEmpty()) {
            groups[emptyList()] = rows.toMutableList()
        } else {
            rows.forEach { row ->
                val rowContext = context(schema, row, outer)
                val key = statement.groupBy.map { context(rowContext) { it.evaluate() } }
                groups.getOrPut(key) { mutableListOf() }.add(row)
            }
        }
        val orderedGroups =
            if (statement.groupBy.isEmpty()) {
                groups.values.toList()
            } else {
                groups.entries
                    .sortedWith { left, right -> compareKeys(left.key, right.key) }
                    .map { it.value }
            }
        var outputs = orderedGroups.map { groupRows -> groupOutput(expressions, groupRows, schema, outer, extremal) }
        statement.having?.let { having ->
            outputs =
                outputs.filter { [projected, first, rows] ->
                    val projectedContext =
                        Context(names.map { column -> ColumnReference(column) }, projected, outer, runner)
                    val sourceValues = first?.values ?: List(schema.size) { Value.Null }
                    val havingContext = context(schema, Row(sourceValues), projectedContext)
                    context(havingContext) { evaluateGrouped(having, rows, schema) }.asPredicate(HAVING)
                }
        }
        if (statement.distinct) outputs = distinctGroupOutputs(outputs)
        val sorted =
            if (statement.orderBy.isEmpty()) {
                outputs.map { it.projected }
            } else {
                sortGroups(statement, schema, names, outputs, outer)
            }
        return takeLimit(sorted, statement.limit, statement.offset)
    }

    private fun singleExtremalFunction(
        expressions: List<Expression>,
        having: Expression?,
        orderBy: List<Statement.OrderItem>,
    ): Expression.Function? {
        val found = mutableListOf<Expression.Function>()
        expressions.forEach { collectExtremal(it, found) }
        having?.let { collectExtremal(it, found) }
        orderBy.forEach { collectExtremal(it.expression, found) }
        val unique = found.distinctBy { function -> found.indexOfFirst { sameFunction(it, function) } }
        return unique.lastOrNull()
    }

    private fun collectExtremal(
        expression: Expression,
        found: MutableList<Expression.Function>,
    ) {
        when (expression) {
            is Expression.Function -> {
                val name = expression.name
                if (isAggregate(name)) {
                    if ((name.equals(MIN, ignoreCase = true) || name.equals(MAX, ignoreCase = true)) &&
                        !expression.star &&
                        expression.arguments.size == 1
                    ) {
                        found += expression
                    }
                } else {
                    expression.arguments.forEach { collectExtremal(it, found) }
                }
            }

            is Expression.ScalarFunction -> {
                expression.arguments.forEach { collectExtremal(it, found) }
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                collectExtremal(left, found)
                collectExtremal(right, found)
            }

            is Expression.Not -> {
                collectExtremal(expression.operand, found)
            }

            is Expression.Minus -> {
                collectExtremal(expression.operand, found)
            }

            is Expression.IsNull -> {
                collectExtremal(expression.operand, found)
            }

            is Expression.Cast -> {
                collectExtremal(expression.operand, found)
            }

            is Expression.In -> {
                val [operand, elements] = expression
                collectExtremal(operand, found)
                elements.forEach { collectExtremal(it, found) }
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                collectExtremal(operand, found)
                collectExtremal(low, found)
                collectExtremal(high, found)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                collectExtremal(operand, found)
                collectExtremal(pattern, found)
                escape?.let { collectExtremal(it, found) }
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                operand?.let { collectExtremal(it, found) }
                whens.forEach { [condition, result] ->
                    collectExtremal(condition, found)
                    collectExtremal(result, found)
                }
                elseResult?.let { collectExtremal(it, found) }
            }

            is Expression.Quantified -> {
                collectExtremal(expression.left, found)
            }

            is Expression.Column,
            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Exists,
            is Expression.Subquery,
            is Expression.Placeholder,
            -> {}
        }
    }

    private fun extremalRow(
        function: Expression.Function,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
        outer: Context?,
    ): Row? {
        val argument = function.arguments.single()
        val minimum = function.name.equals(MIN, ignoreCase = true)
        var best: Pair<Row, Value>? = null
        for (row in groupRows) {
            val value = context(context(schema, row, outer)) { argument.evaluate() }
            if (value is Value.Null) continue
            val current = best
            val better =
                current == null ||
                    if (minimum) compare(value, current.second) < 0 else compare(value, current.second) > 0
            if (better) best = row to value
        }
        return best?.first
    }

    private fun groupOutput(
        expressions: List<Expression>,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
        outer: Context?,
        extremal: Expression.Function?,
    ): Output {
        val representative = extremal?.let { extremalRow(it, groupRows, schema, outer) } ?: groupRows.firstOrNull()
        val representativeRow = representative ?: Row(List(schema.size) { Value.Null })
        val representativeContext = context(schema, representativeRow, outer)
        val projected =
            Row(expressions.map { context(representativeContext) { evaluateGrouped(it, groupRows, schema) } })
        return Output(projected, representative, groupRows)
    }

    private fun distinctGroupOutputs(outputs: List<Output>): List<Output> {
        val seen = mutableSetOf<Row>()
        return outputs.filter { seen.add(it.projected) }
    }

    private fun sortGroups(
        statement: Statement.Select,
        schema: List<ColumnReference>,
        names: List<String>,
        outputs: List<Output>,
        outer: Context?,
    ): List<Row> {
        val [_, _, _, _, groupBy, orderBy, _, _, _] = statement
        val aliases = names.toSet()
        orderBy.forEach { validateGrouped(it.expression, groupBy, aliases) }
        val keyed =
            outputs.map { [projected, first, rows] ->
                val orderRowContext = orderContext(names, projected, schema, first, outer)
                projected to
                    orderBy.map { item ->
                        orderValue(item.expression, projected) {
                            context(orderRowContext) { evaluateGrouped(item.expression, rows, schema) }
                        }
                    }
            }
        return keyed.sortedWith { a, b -> compareKeys(a.second, b.second, orderBy) }.map { it.first }
    }

    private fun takeLimit(
        rows: List<Row>,
        limit: Int?,
        offset: Int = 0,
    ): List<Row> =
        rows.drop(offset.coerceAtLeast(0)).let { dropped -> if (limit == null) dropped else dropped.take(limit.coerceAtLeast(0)) }

    private fun resolveSource(
        ref: Statement.TableReference,
        whereForIndex: Expression? = null,
    ): Pair<List<ColumnReference>, List<Row>> {
        val [name, alias, subquery, joinedHead, joinedJoins] = ref
        if (joinedHead != null) {
            var [schema, rows] = joinedSource(joinedHead, joinedJoins, null, null)
            if (alias != null) {
                schema = schema.map { ColumnReference(it.name, alias) }
            }
            return schema to rows
        }
        if (subquery != null) {
            val subqueryAlias = alias ?: fail("Subquery in FROM must have an alias")
            val [names, rows] = executeQuery(subquery, null)
            return names.map { ColumnReference(it, subqueryAlias) } to rows
        }
        val tableName = name ?: fail("Table name missing in FROM")
        val view = catalog.viewOrNull(tableName)
        if (view != null) {
            val [viewName, viewQuery, viewColumns] = view
            val [names, rows] = executeQuery(viewQuery, null)
            val effectiveNames = viewColumns ?: names
            if (effectiveNames.size != names.size) {
                fail(viewArityMessage(viewName, effectiveNames.size, names.size))
            }
            val qualifier = alias ?: viewName
            return effectiveNames.map { ColumnReference(it, qualifier) } to rows
        }
        val table = catalog.table(tableName)
        val qualifier = alias ?: table.name
        val rows = indexedRows(table, whereForIndex) ?: table.rows.toList()
        return schemaOf(table, qualifier) to rows
    }

    private fun indexedRows(
        table: Table,
        where: Expression?,
    ): List<Row>? {
        if (where == null) return null
        val [name, key] = pick(table, catalog.indexes(), where) ?: return null
        return table.lookup(name, key)?.toList()
    }

    private fun joinedSource(
        from: Statement.TableReference?,
        joins: List<Statement.Join>,
        outer: Context?,
        where: Expression?,
    ): Pair<List<ColumnReference>, List<Row>> {
        if (from == null) {
            if (joins.isNotEmpty()) fail("JOIN requires a FROM clause")
            return emptyList<ColumnReference>() to listOf(Row(emptyList()))
        }
        val segments = segments(from, joins)
        val evaluated = segments.map { segment -> segmentSource(segment, outer, where.takeIf { joins.isEmpty() }) }
        if (evaluated.size == 1) return evaluated.first()
        val order = greedyOrder(evaluated.map { it.first }, conjuncts(where), outer)
        var [schema, rows] = evaluated[order.first()]
        rows = pushDown(rows, schema, where, outer)
        for (position in 1 until order.size) {
            val [segmentSchema, segmentRows] = evaluated[order[position]]
            val filteredSegment = pushDown(segmentRows, segmentSchema, where, outer)
            val combinedSchema = schema + segmentSchema
            val applicable = conjuncts(where).filter { isApplicable(it, combinedSchema, outer) }
            val crossed = mutableListOf<Row>()
            for (left in rows) {
                for (right in filteredSegment) {
                    val combined = Row(left.values + right.values)
                    val accepted =
                        applicable.all { conjunct ->
                            context(context(combinedSchema, combined, outer)) { conjunct.evaluate() }.asPredicate(WHERE)
                        }
                    if (accepted) crossed += combined
                }
            }
            rows = crossed
            schema = combinedSchema
        }
        return restoreSegmentOrder(evaluated, order, rows)
    }

    private fun greedyOrder(
        schemas: List<List<ColumnReference>>,
        conjunctList: List<Expression>,
        outer: Context?,
    ): List<Int> {
        val remaining = (1 until schemas.size).toMutableList()
        val order = mutableListOf(0)
        var current = schemas.first()
        while (remaining.isNotEmpty()) {
            var best: Int? = null
            var bestScore = -1
            for (candidate in remaining) {
                val score = conjunctList.count { isApplicable(it, current + schemas[candidate], outer) }
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
            val chosen = checkNotNull(best)
            order += chosen
            remaining.remove(chosen)
            current = current + schemas[chosen]
        }
        return order
    }

    private fun restoreSegmentOrder(
        evaluated: List<Pair<List<ColumnReference>, List<Row>>>,
        order: List<Int>,
        rows: List<Row>,
    ): Pair<List<ColumnReference>, List<Row>> {
        if (order == evaluated.indices.toList()) {
            return evaluated.flatMap { it.first } to rows
        }
        val widths = evaluated.map { it.first.size }
        val chosenOffset = mutableMapOf<Int, Int>()
        var offset = 0
        for (segment in order) {
            chosenOffset[segment] = offset
            offset += widths[segment]
        }
        val permutation = mutableListOf<Int>()
        evaluated.indices.forEach { segment ->
            for (column in 0 until widths[segment]) {
                permutation += checkNotNull(chosenOffset[segment]) + column
            }
        }
        val restored = rows.map { row -> Row(permutation.map { row.values[it] }) }
        return evaluated.flatMap { it.first } to restored
    }

    private fun pushDown(
        rows: List<Row>,
        schema: List<ColumnReference>,
        where: Expression?,
        outer: Context?,
    ): List<Row> {
        if (rows.isEmpty()) return rows
        val applicable = conjuncts(where).filter { isApplicable(it, schema, outer) }
        if (applicable.isEmpty()) return rows
        return rows.filter { row ->
            applicable.all { conjunct ->
                context(context(schema, row, outer)) { conjunct.evaluate() }.asPredicate(WHERE)
            }
        }
    }

    private fun conjuncts(expression: Expression?): List<Expression> =
        when {
            expression == null -> {
                emptyList()
            }

            expression is Expression.Binary && expression.operator == Expression.Operator.AND -> {
                val [left, _, right] = expression
                conjuncts(left) + conjuncts(right)
            }

            else -> {
                listOf(expression)
            }
        }

    private fun isApplicable(
        conjunct: Expression,
        schema: List<ColumnReference>,
        outer: Context?,
    ): Boolean {
        val dummy = Row(List(schema.size) { Value.Null })
        return try {
            context(context(schema, dummy, outer)) { conjunct.evaluate() }
            true
        } catch (exception: Failure) {
            false
        }
    }

    private fun segments(
        from: Statement.TableReference,
        joins: List<Statement.Join>,
    ): List<Pair<Statement.TableReference, List<Statement.Join>>> {
        val segments = mutableListOf<Pair<Statement.TableReference, List<Statement.Join>>>()
        var head = from
        var segmentJoins = mutableListOf<Statement.Join>()
        for (join in joins) {
            if (join.comma) {
                segments += head to segmentJoins
                head = join.table
                segmentJoins = mutableListOf()
            } else {
                segmentJoins += join
            }
        }
        segments += head to segmentJoins
        return segments
    }

    private fun segmentSource(
        segment: Pair<Statement.TableReference, List<Statement.Join>>,
        outer: Context?,
        where: Expression?,
    ): Pair<List<ColumnReference>, List<Row>> {
        val [head, segmentJoins] = segment
        var [schema, rows] = resolveSource(head, where)
        segmentJoins.forEach { join ->
            val [joinedSchema, joinedRows] = joinOne(schema, rows, join, outer)
            schema = joinedSchema
            rows = joinedRows
        }
        return schema to rows
    }

    private fun joinOne(
        schema: List<ColumnReference>,
        rows: List<Row>,
        join: Statement.Join,
        outer: Context?,
    ): Pair<List<ColumnReference>, List<Row>> {
        val [rightSchema, rightRows] = resolveSource(join.table)
        val combined = schema + rightSchema
        val joinColumns = determineJoinColumns(schema, rightSchema, join)
        join.on?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, combined, outer)
        }
        val leftJoinIndexes = joinColumnIndexes(schema, joinColumns)
        val rightJoinIndexes = joinColumnIndexes(rightSchema, joinColumns)
        val rightJoinIndexSet = rightJoinIndexes.toSet()
        val outputSchema =
            if (joinColumns == null) {
                combined
            } else {
                schema + rightSchema.filterIndexed { index, _ -> index !in rightJoinIndexSet }
            }
        val matchedRight = BooleanArray(rightRows.size)
        val output = mutableListOf<Row>()
        rows.forEach { left ->
            var matched = false
            rightRows.forEachIndexed { rightIndex, right ->
                val matches = joinMatches(left, right, combined, join, joinColumns != null, leftJoinIndexes, rightJoinIndexes, outer)
                if (matches) {
                    matched = true
                    matchedRight[rightIndex] = true
                    output += pruneJoinedRow(left.values + right.values, schema.size, rightJoinIndexSet)
                }
            }
            if (!matched && (join.type == Statement.JoinType.LEFT || join.type == Statement.JoinType.FULL)) {
                val padded = List(rightSchema.size) { Value.Null }
                output += pruneJoinedRow(left.values + padded, schema.size, rightJoinIndexSet)
            }
        }
        if (join.type == Statement.JoinType.RIGHT || join.type == Statement.JoinType.FULL) {
            rightRows.forEachIndexed { rightIndex, right ->
                if (!matchedRight[rightIndex]) {
                    output +=
                        unmatchedRightRow(schema, right, leftJoinIndexes, rightJoinIndexes, rightJoinIndexSet)
                }
            }
        }
        return outputSchema to output
    }

    private fun unmatchedRightRow(
        schema: List<ColumnReference>,
        right: Row,
        leftJoinIndexes: List<Int>,
        rightJoinIndexes: List<Int>,
        rightJoinIndexSet: Set<Int>,
    ): Row {
        val [values] = right
        val leftPadded = MutableList<Value>(schema.size) { Value.Null }
        if (leftJoinIndexes.isNotEmpty()) {
            leftJoinIndexes.zip(rightJoinIndexes).forEach { [leftIndex, rightIndex] ->
                leftPadded[leftIndex] = values[rightIndex]
            }
        }
        return pruneJoinedRow(leftPadded.toList() + values, schema.size, rightJoinIndexSet)
    }

    private fun pruneJoinedRow(
        combined: List<Value>,
        leftSize: Int,
        rightJoinIndexes: Set<Int>,
    ): Row =
        if (rightJoinIndexes.isEmpty()) {
            Row(combined)
        } else {
            Row(combined.filterIndexed { index, _ -> index < leftSize || index - leftSize !in rightJoinIndexes })
        }

    private fun determineJoinColumns(
        schema: List<ColumnReference>,
        rightSchema: List<ColumnReference>,
        join: Statement.Join,
    ): List<String>? {
        val [_, _, _, columnNames, natural] = join
        if (natural) {
            val rightNames = rightSchema.map { it.name.lowercase() }.toSet()
            return schema
                .map { it.name }
                .distinctBy { it.lowercase() }
                .filter { it.lowercase() in rightNames }
        }
        val using = columnNames ?: return null
        using.forEach { name ->
            if (schema.none { it.name.equals(name, ignoreCase = true) }) throw Failure(UNKNOWN_COLUMN_PREFIX + name)
            if (rightSchema.none { it.name.equals(name, ignoreCase = true) }) throw Failure(UNKNOWN_COLUMN_PREFIX + name)
        }
        return using
    }

    private fun joinColumnIndexes(
        schema: List<ColumnReference>,
        joinColumns: List<String>?,
    ): List<Int> {
        if (joinColumns == null) return emptyList()
        return joinColumns.map { name ->
            val index = schema.indexOfFirst { it.name.equals(name, ignoreCase = true) }
            if (index < 0) throw Failure(UNKNOWN_COLUMN_PREFIX + name)
            index
        }
    }

    private fun joinMatches(
        left: Row,
        right: Row,
        combinedSchema: List<ColumnReference>,
        join: Statement.Join,
        usingColumns: Boolean,
        leftJoinIndexes: List<Int>,
        rightJoinIndexes: List<Int>,
        outer: Context?,
    ): Boolean {
        val [leftValues] = left
        val [rightValues] = right
        if (usingColumns) {
            return leftJoinIndexes.zip(rightJoinIndexes).all { [leftIndex, rightIndex] ->
                valuesEqual(leftValues[leftIndex], rightValues[rightIndex])
            }
        }
        val on = join.on ?: return true
        val combined = Row(leftValues + rightValues)
        return context(context(combinedSchema, combined, outer)) { on.evaluate() }.asPredicate(JOIN_ON)
    }

    private fun valueFamily(value: Value): String? =
        when (value) {
            is Value.Null -> null
            is Value.Integer, is Value.Decimal, is Value.Real -> "NUMERIC"
            is Value.Text -> "TEXT"
            is Value.Boolean -> "BOOL"
            is Value.Date -> "DATE"
            is Value.Time -> "TIME"
            is Value.Timestamp -> "TIMESTAMP"
            is Value.Blob -> "BLOB"
        }

    private fun valuesEqual(
        left: Value,
        right: Value,
    ): Boolean {
        if (left is Value.Null || right is Value.Null) return false
        return valueFamily(left) == valueFamily(right) && compare(left, right) == 0
    }

    private fun executeCompound(
        compound: Statement.Compound,
        outer: Context?,
    ): Pair<List<String>, List<Row>> {
        val [firstNames, firstRows] = executeSelectComponent(compound.first, outer)
        val parts = mutableListOf(Part(null, false, firstRows))
        compound.operations.forEach { [operator, all, select] ->
            val [resultNames, resultRows] = executeSelectComponent(select, outer)
            checkCompoundArity(firstNames.size, resultNames.size, operator.name)
            checkCompoundTypes(parts.last().rows, resultRows, operator.name)
            parts += Part(operator.name, all, resultRows)
        }
        val combined = combineCompoundParts(parts)
        return firstNames to orderCompoundRows(compound, combined, firstNames, outer)
    }

    private fun executeSelectComponent(
        select: Statement.Select,
        outer: Context?,
    ): Pair<List<String>, List<Row>> {
        val stripped =
            if (select.orderBy.isEmpty() && select.limit == null && select.offset == 0) {
                select
            } else {
                select.copy(orderBy = emptyList(), limit = null, offset = 0)
            }
        return executeSelect(stripped, outer)
    }

    private fun checkCompoundArity(
        leftSize: Int,
        rightSize: Int,
        operator: String,
    ) {
        if (leftSize != rightSize) {
            throw Failure(
                "SELECTs to the left and right of $operator do not have the same number of result columns",
            )
        }
    }

    private fun checkCompoundTypes(
        leftRows: List<Row>,
        rightRows: List<Row>,
        operator: String,
    ) {
        if (leftRows.isEmpty() || rightRows.isEmpty()) return
        val width = leftRows.first().values.size
        for (index in 0..<width) {
            val leftFamily = firstValueFamily(leftRows, index)
            val rightFamily = firstValueFamily(rightRows, index)
            if (leftFamily != null && rightFamily != null && leftFamily != rightFamily) {
                throw Failure(
                    "SELECTs to the left and right of $operator have incompatible column types in column ${index + 1} " +
                        "($leftFamily vs $rightFamily)",
                )
            }
        }
    }

    private fun firstValueFamily(
        rows: List<Row>,
        index: Int,
    ): String? = rows.firstNotNullOfOrNull { row -> valueFamily(row.values[index]) }

    private fun combineCompoundParts(parts: List<Part>): List<Row> {
        val terms = mutableListOf<Term>()
        var currentRows = parts.first().rows
        var currentOperator: String? = null
        var currentAll = false
        parts.drop(1).forEach { [operator, all, rows] ->
            if (operator == Statement.SetOperation.INTERSECT.name) {
                currentRows = intersectRows(currentRows, rows, all)
            } else {
                terms += Term(currentOperator, currentAll, currentRows)
                currentOperator = operator
                currentAll = all
                currentRows = rows
            }
        }
        terms += Term(currentOperator, currentAll, currentRows)
        var result = terms.first().rows
        terms.drop(1).forEach { [operator, all, rows] ->
            result =
                if (operator == Statement.SetOperation.EXCEPT.name) {
                    exceptRows(result, rows, all)
                } else {
                    unionRows(result, rows, all)
                }
        }
        return result
    }

    private fun orderCompoundRows(
        compound: Statement.Compound,
        rows: List<Row>,
        names: List<String>,
        outer: Context?,
    ): List<Row> {
        val [_, _, orderBy, limit, offset] = compound
        if (orderBy.isEmpty()) return takeLimit(rows, limit, offset)
        val namesSchema = names.map { ColumnReference(it) }
        orderBy.forEach { [expression, _] ->
            validateFunctions(expression, allowAggregates = false)
            validateColumns(expression, namesSchema, outer)
        }
        val keyed =
            rows.map { row ->
                row to
                    orderBy.map { item ->
                        orderValue(item.expression, row) { context(context(namesSchema, row, outer)) { item.expression.evaluate() } }
                    }
            }
        val sorted = keyed.sortedWith { a, b -> compareKeys(a.second, b.second, orderBy) }
        return takeLimit(sorted.map { it.first }, limit, offset)
    }

    private fun unionRows(
        left: List<Row>,
        right: List<Row>,
        all: Boolean,
    ): List<Row> = if (all) left + right else distinctCanonical(left + right)

    private fun intersectRows(
        left: List<Row>,
        right: List<Row>,
        all: Boolean,
    ): List<Row> {
        if (!all) {
            val rightKeys = right.map { canonicalValues(it.values) }.toSet()
            return distinctCanonical(left.filter { canonicalValues(it.values) in rightKeys })
        }
        val counts = right.groupingBy { canonicalValues(it.values) }.eachCount().toMutableMap()
        val result = mutableListOf<Row>()
        left.forEach { row ->
            val key = canonicalValues(row.values)
            val remaining = counts[key] ?: 0
            if (remaining > 0) {
                result += row
                counts[key] = remaining - 1
            }
        }
        return result
    }

    private fun exceptRows(
        left: List<Row>,
        right: List<Row>,
        all: Boolean,
    ): List<Row> {
        if (!all) {
            val rightKeys = right.map { canonicalValues(it.values) }.toSet()
            return distinctCanonical(left.filter { canonicalValues(it.values) !in rightKeys })
        }
        val counts = right.groupingBy { canonicalValues(it.values) }.eachCount().toMutableMap()
        val result = mutableListOf<Row>()
        left.forEach { row ->
            val key = canonicalValues(row.values)
            val remaining = counts[key] ?: 0
            if (remaining > 0) {
                counts[key] = remaining - 1
            } else {
                result += row
            }
        }
        return result
    }

    private fun distinctCanonical(rows: List<Row>): List<Row> {
        val seen = mutableSetOf<List<Value>>()
        val result = mutableListOf<Row>()
        rows.forEach { row ->
            if (seen.add(canonicalValues(row.values))) result += row
        }
        return result
    }

    context(firstContext: Context)
    private fun evaluateGrouped(
        expression: Expression,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
    ): Value =
        when (expression) {
            is Expression.Function -> {
                aggregateValue(expression, groupRows, schema, firstContext.outer)
            }

            is Expression.Literal -> {
                expression.value
            }

            is Expression.Column -> {
                expression.evaluate()
            }

            is Expression.Binary -> {
                val [left, operator, right] = expression
                val binary =
                    Expression.Binary(
                        Expression.Literal(evaluateGrouped(left, groupRows, schema)),
                        operator,
                        Expression.Literal(evaluateGrouped(right, groupRows, schema)),
                    )
                binary.evaluate()
            }

            is Expression.Not -> {
                val rebuilt =
                    Expression.Not(
                        Expression.Literal(evaluateGrouped(expression.operand, groupRows, schema)),
                    )
                rebuilt.evaluate()
            }

            is Expression.Exists, is Expression.Subquery, is Expression.DefaultValue, is Expression.Placeholder -> {
                expression.evaluate()
            }

            else -> {
                evaluateGroupedComplex(expression, groupRows, schema)
            }
        }

    context(firstContext: Context)
    private fun evaluateGroupedComplex(
        expression: Expression,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
    ): Value =
        when (expression) {
            is Expression.Minus -> {
                val rebuilt =
                    Expression.Minus(
                        groupedLiteral(expression.operand, groupRows, schema),
                    )
                rebuilt.evaluate()
            }

            is Expression.IsNull -> {
                val [operand, negated] = expression
                val rebuilt =
                    Expression.IsNull(
                        groupedLiteral(operand, groupRows, schema),
                        negated,
                    )
                rebuilt.evaluate()
            }

            is Expression.In -> {
                val [operand, elements, subquery, negated] = expression
                val rebuilt =
                    Expression.In(
                        groupedLiteral(operand, groupRows, schema),
                        elements.map { groupedLiteral(it, groupRows, schema) },
                        subquery,
                        negated,
                    )
                rebuilt.evaluate()
            }

            is Expression.Between -> {
                val [operand, low, high, negated] = expression
                val rebuilt =
                    Expression.Between(
                        groupedLiteral(operand, groupRows, schema),
                        groupedLiteral(low, groupRows, schema),
                        groupedLiteral(high, groupRows, schema),
                        negated,
                    )
                rebuilt.evaluate()
            }

            is Expression.Like -> {
                val [operand, pattern, escape, negated] = expression
                val rebuilt =
                    Expression.Like(
                        groupedLiteral(operand, groupRows, schema),
                        groupedLiteral(pattern, groupRows, schema),
                        escape?.let { groupedLiteral(it, groupRows, schema) },
                        negated,
                    )
                rebuilt.evaluate()
            }

            is Expression.Quantified -> {
                val [left, operator, quantifier, query] = expression
                val rebuilt =
                    Expression.Quantified(
                        groupedLiteral(left, groupRows, schema),
                        operator,
                        quantifier,
                        query,
                    )
                rebuilt.evaluate()
            }

            is Expression.Case -> {
                evaluateGroupedCase(expression, groupRows, schema)
            }

            is Expression.Cast -> {
                val [operand, target] = expression
                val rebuilt =
                    Expression.Cast(
                        groupedLiteral(operand, groupRows, schema),
                        target,
                    )
                rebuilt.evaluate()
            }

            is Expression.ScalarFunction -> {
                val [name, arguments] = expression
                val rebuilt =
                    Expression.ScalarFunction(
                        name,
                        arguments.map { groupedLiteral(it, groupRows, schema) },
                    )
                rebuilt.evaluate()
            }

            else -> {
                error("Handled by evaluateGrouped")
            }
        }

    context(firstContext: Context)
    private fun evaluateGroupedCase(
        expression: Expression.Case,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
    ): Value {
        val [operand, whens, elseResult] = expression
        val rebuilt =
            Expression.Case(
                operand?.let { groupedLiteral(it, groupRows, schema) },
                whens.map { [condition, result] ->
                    Expression.CaseWhen(
                        groupedLiteral(condition, groupRows, schema),
                        groupedLiteral(result, groupRows, schema),
                    )
                },
                elseResult?.let { groupedLiteral(it, groupRows, schema) },
            )
        return rebuilt.evaluate()
    }

    context(firstContext: Context)
    private fun groupedLiteral(
        expression: Expression,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
    ): Expression.Literal = Expression.Literal(evaluateGrouped(expression, groupRows, schema))

    private fun aggregateValue(
        function: Expression.Function,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
        outer: Context?,
    ): Value {
        val name = function.name.uppercase()
        return if (function.star) countStar(name, groupRows) else aggregateArgument(name, function, groupRows, schema, outer)
    }

    private fun countStar(
        name: String,
        groupRows: List<Row>,
    ): Value {
        if (name != COUNT) throw Failure("$name(*) is not supported")
        return Value.Integer(groupRows.size.toLong())
    }

    private fun aggregateArgument(
        name: String,
        function: Expression.Function,
        groupRows: List<Row>,
        schema: List<ColumnReference>,
        outer: Context?,
    ): Value {
        val [_, functionArguments, _, distinct] = function
        if (functionArguments.size != 1) throw Failure("Aggregate $name expects one argument")
        val argument = functionArguments[0]
        val evaluated =
            groupRows
                .map { context(context(schema, it, outer)) { argument.evaluate() } }
                .filter { it !is Value.Null }
        val values = if (distinct) evaluated.distinctBy(::canonicalValue) else evaluated
        return when (name) {
            COUNT -> Value.Integer(values.size.toLong())
            SUM -> sumValues(values)
            AVG -> averageValues(values)
            MIN -> values.minWithOrNull(Comparator { a, b -> compare(a, b) }) ?: Value.Null
            MAX -> values.maxWithOrNull(Comparator { a, b -> compare(a, b) }) ?: Value.Null
            else -> throw Failure("Unknown function: $name")
        }
    }

    private fun sumValues(values: List<Value>): Value {
        if (values.isEmpty()) return Value.Null
        values.firstOrNull { it !is Value.Integer && it !is Value.Decimal && it !is Value.Real }?.let {
            throw Failure("SUM requires numeric values, got $it")
        }
        if (values.all { it is Value.Integer }) return sumIntegers(values)
        if (values.any { it is Value.Real }) return Value.Real(values.sumOf { toBigDecimalValue(it).toDouble() })
        var total = BigDecimal.ZERO
        values.forEach { total = total.add(toBigDecimalValue(it)) }
        return Value.Decimal(total)
    }

    private fun sumIntegers(values: List<Value>): Value {
        var total = 0L
        try {
            values.filterIsInstance<Value.Integer>().forEach { value ->
                total = Math.addExact(total, value.value)
            }
        } catch (exception: ArithmeticException) {
            throw Failure("SUM overflowed INT", cause = exception)
        }
        return Value.Integer(total)
    }

    private fun averageValues(values: List<Value>): Value {
        if (values.isEmpty()) return Value.Null
        values.firstOrNull { it !is Value.Integer && it !is Value.Decimal && it !is Value.Real }?.let {
            throw Failure("AVG requires numeric values, got $it")
        }
        if (values.any { it is Value.Real }) {
            return Value.Real(values.sumOf { toBigDecimalValue(it).toDouble() } / values.size)
        }
        var total = BigDecimal.ZERO
        values.forEach { total = total.add(toBigDecimalValue(it)) }
        val average = total.divide(BigDecimal.valueOf(values.size.toLong()), 10, RoundingMode.HALF_UP)
        return Value.Decimal(average)
    }

    private fun toBigDecimalValue(value: Value): BigDecimal =
        when (value) {
            is Value.Integer -> BigDecimal.valueOf(value.value)
            is Value.Decimal -> value.value
            is Value.Real -> BigDecimal.valueOf(value.value)
            else -> throw Failure("Numeric value required, got $value")
        }

    private fun validateGrouped(
        expression: Expression,
        groupBy: List<Expression>,
        aliases: Set<String> = emptySet(),
    ) {
        if (groupBy.any { sameExpression(it, expression) }) return
        when (expression) {
            is Expression.Function -> {
                validateAggregate(expression)
            }

            is Expression.Column -> {
                // Bare columns are allowed (SQLite semantics): they evaluate against the representative row.
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                validateGrouped(left, groupBy, aliases)
                validateGrouped(right, groupBy, aliases)
            }

            is Expression.Not -> {
                validateGrouped(expression.operand, groupBy, aliases)
            }

            is Expression.Literal, is Expression.DefaultValue, is Expression.Exists, is Expression.Subquery,
            is Expression.Placeholder,
            -> {
                return
            }

            else -> {
                validateGroupedComplex(expression, groupBy, aliases)
            }
        }
    }

    private fun validateGroupedComplex(
        expression: Expression,
        groupBy: List<Expression>,
        aliases: Set<String>,
    ) {
        when (expression) {
            is Expression.Minus -> {
                validateGrouped(expression.operand, groupBy, aliases)
            }

            is Expression.IsNull -> {
                validateGrouped(expression.operand, groupBy, aliases)
            }

            is Expression.In -> {
                val [operand, elements] = expression
                validateGrouped(operand, groupBy, aliases)
                elements.forEach { validateGrouped(it, groupBy, aliases) }
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                validateGrouped(operand, groupBy, aliases)
                validateGrouped(low, groupBy, aliases)
                validateGrouped(high, groupBy, aliases)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                validateGrouped(operand, groupBy, aliases)
                validateGrouped(pattern, groupBy, aliases)
                escape?.let { validateGrouped(it, groupBy, aliases) }
            }

            else -> {
                validateGroupedComplexSecond(expression, groupBy, aliases)
            }
        }
    }

    private fun validateGroupedComplexSecond(
        expression: Expression,
        groupBy: List<Expression>,
        aliases: Set<String>,
    ) {
        when (expression) {
            is Expression.Quantified -> {
                validateGrouped(expression.left, groupBy, aliases)
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                operand?.let { validateGrouped(it, groupBy, aliases) }
                whens.forEach { [condition, result] ->
                    validateGrouped(condition, groupBy, aliases)
                    validateGrouped(result, groupBy, aliases)
                }
                elseResult?.let { validateGrouped(it, groupBy, aliases) }
            }

            is Expression.Cast -> {
                validateGrouped(expression.operand, groupBy, aliases)
            }

            is Expression.ScalarFunction -> {
                expression.arguments.forEach { validateGrouped(it, groupBy, aliases) }
            }

            else -> {
                error("Handled by validateGrouped")
            }
        }
    }

    private fun validateAggregate(expression: Expression.Function) {
        val [name, arguments] = expression
        if (!isAggregate(name)) throw Failure("Unknown function: $name")
        arguments.forEach {
            if (containsAggregate(it)) throw Failure("Nested aggregate functions are not allowed")
        }
    }

    private fun sameExpression(
        left: Expression,
        right: Expression,
    ): Boolean =
        when {
            left is Expression.Column && right is Expression.Column -> sameColumn(left, right)
            left is Expression.Literal && right is Expression.Literal -> left.value == right.value
            left is Expression.Function && right is Expression.Function -> sameFunction(left, right)
            left is Expression.Binary && right is Expression.Binary -> sameBinary(left, right)
            left is Expression.Not && right is Expression.Not -> sameExpression(left.operand, right.operand)
            left is Expression.DefaultValue && right is Expression.DefaultValue -> true
            else -> sameExpressionComplex(left, right)
        }

    private fun sameExpressionComplex(
        left: Expression,
        right: Expression,
    ): Boolean =
        when {
            left is Expression.Minus && right is Expression.Minus -> {
                sameExpression(left.operand, right.operand)
            }

            left is Expression.IsNull && right is Expression.IsNull -> {
                val [leftOperand, leftNegated] = left
                val [rightOperand, rightNegated] = right
                leftNegated == rightNegated && sameExpression(leftOperand, rightOperand)
            }

            left is Expression.In && right is Expression.In -> {
                sameIn(left, right)
            }

            left is Expression.Between && right is Expression.Between -> {
                sameBetween(left, right)
            }

            else -> {
                sameExpressionComplexSecond(left, right)
            }
        }

    private fun sameExpressionComplexSecond(
        left: Expression,
        right: Expression,
    ): Boolean =
        when {
            left is Expression.Like && right is Expression.Like -> sameLike(left, right)
            left is Expression.Exists && right is Expression.Exists -> left.query == right.query
            left is Expression.Subquery && right is Expression.Subquery -> left.query == right.query
            left is Expression.Quantified && right is Expression.Quantified -> sameQuantified(left, right)
            else -> sameExpressionComplexThird(left, right)
        }

    private fun sameExpressionComplexThird(
        left: Expression,
        right: Expression,
    ): Boolean =
        when {
            left is Expression.Case && right is Expression.Case -> {
                sameCase(left, right)
            }

            left is Expression.Cast && right is Expression.Cast -> {
                val [leftOperand, leftTarget] = left
                val [rightOperand, rightTarget] = right
                leftTarget == rightTarget && sameExpression(leftOperand, rightOperand)
            }

            left is Expression.ScalarFunction && right is Expression.ScalarFunction -> {
                val [leftName, leftArguments] = left
                val [rightName, rightArguments] = right
                leftName.equals(rightName, ignoreCase = true) && sameExpressionList(leftArguments, rightArguments)
            }

            left is Expression.Placeholder && right is Expression.Placeholder -> {
                left.index == right.index
            }

            else -> {
                false
            }
        }

    private fun sameBetween(
        left: Expression.Between,
        right: Expression.Between,
    ): Boolean {
        val [leftOperand, leftLow, leftHigh, leftNegated] = left
        val [rightOperand, rightLow, rightHigh, rightNegated] = right
        if (leftNegated != rightNegated) return false
        if (!sameExpression(leftOperand, rightOperand)) return false
        if (!sameExpression(leftLow, rightLow)) return false
        return sameExpression(leftHigh, rightHigh)
    }

    private fun sameLike(
        left: Expression.Like,
        right: Expression.Like,
    ): Boolean {
        val [leftOperand, leftPattern, leftEscape, leftNegated] = left
        val [rightOperand, rightPattern, rightEscape, rightNegated] = right
        if (leftNegated != rightNegated) return false
        if (!sameExpression(leftOperand, rightOperand)) return false
        if (!sameExpression(leftPattern, rightPattern)) return false
        return sameNullableExpression(leftEscape, rightEscape)
    }

    private fun sameQuantified(
        left: Expression.Quantified,
        right: Expression.Quantified,
    ): Boolean {
        val [leftExpression, leftOperator, leftQuantifier, leftQuery] = left
        val [rightExpression, rightOperator, rightQuantifier, rightQuery] = right
        if (leftOperator != rightOperator) return false
        if (leftQuantifier != rightQuantifier) return false
        if (leftQuery != rightQuery) return false
        return sameExpression(leftExpression, rightExpression)
    }

    private fun sameIn(
        left: Expression.In,
        right: Expression.In,
    ): Boolean {
        val [leftOperand, leftElements, leftSubquery, leftNegated] = left
        val [rightOperand, rightElements, rightSubquery, rightNegated] = right
        return leftNegated == rightNegated &&
            leftSubquery == rightSubquery &&
            sameExpression(leftOperand, rightOperand) &&
            sameExpressionList(leftElements, rightElements)
    }

    private fun sameCase(
        left: Expression.Case,
        right: Expression.Case,
    ): Boolean {
        val [leftOperand, leftWhens, leftElseResult] = left
        val [rightOperand, rightWhens, rightElseResult] = right
        if (!sameNullableExpression(leftOperand, rightOperand)) return false
        if (!sameNullableExpression(leftElseResult, rightElseResult)) return false
        if (leftWhens.size != rightWhens.size) return false
        return leftWhens.zip(rightWhens).all { [a, b] ->
            val [aCondition, aResult] = a
            val [bCondition, bResult] = b
            sameExpression(aCondition, bCondition) && sameExpression(aResult, bResult)
        }
    }

    private fun sameNullableExpression(
        left: Expression?,
        right: Expression?,
    ): Boolean =
        when {
            left == null && right == null -> true
            left == null || right == null -> false
            else -> sameExpression(left, right)
        }

    private fun sameExpressionList(
        left: List<Expression>,
        right: List<Expression>,
    ): Boolean = left.size == right.size && left.zip(right).all { [a, b] -> sameExpression(a, b) }

    private fun sameColumn(
        left: Expression.Column,
        right: Expression.Column,
    ): Boolean {
        val [leftName, leftQualifier] = left
        val [rightName, rightQualifier] = right
        return leftName.equals(rightName, ignoreCase = true) &&
            (
                leftQualifier == null ||
                    rightQualifier == null ||
                    leftQualifier.equals(rightQualifier, ignoreCase = true)
            )
    }

    private fun sameFunction(
        left: Expression.Function,
        right: Expression.Function,
    ): Boolean {
        val [leftName, leftArguments, leftStar, leftDistinct] = left
        val [rightName, rightArguments, rightStar, rightDistinct] = right
        return leftName.equals(rightName, ignoreCase = true) &&
            leftStar == rightStar &&
            leftDistinct == rightDistinct &&
            leftArguments.size == rightArguments.size &&
            leftArguments.zip(rightArguments).all { [a, b] -> sameExpression(a, b) }
    }

    private fun sameBinary(
        left: Expression.Binary,
        right: Expression.Binary,
    ): Boolean {
        val [leftLeft, leftOperator, leftRight] = left
        val [rightLeft, rightOperator, rightRight] = right
        return leftOperator == rightOperator &&
            sameExpression(leftLeft, rightLeft) &&
            sameExpression(leftRight, rightRight)
    }

    private fun isAggregate(name: String): Boolean = name.uppercase() in AGGREGATES

    private fun validateFunctions(
        expression: Expression,
        allowAggregates: Boolean = true,
    ) {
        when (expression) {
            is Expression.Function -> {
                validateFunction(expression, allowAggregates)
            }

            is Expression.ScalarFunction -> {
                validateScalarFunction(expression, allowAggregates)
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                validateFunctions(left, allowAggregates)
                validateFunctions(right, allowAggregates)
            }

            is Expression.Not -> {
                validateFunctions(expression.operand, allowAggregates)
            }

            is Expression.Column,
            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Exists,
            is Expression.Subquery,
            is Expression.Placeholder,
            -> {
                return
            }

            else -> {
                validateFunctionsComplex(expression, allowAggregates)
            }
        }
    }

    private fun validateFunctionsComplex(
        expression: Expression,
        allowAggregates: Boolean,
    ) {
        when (expression) {
            is Expression.Minus -> {
                validateFunctions(expression.operand, allowAggregates)
            }

            is Expression.IsNull -> {
                validateFunctions(expression.operand, allowAggregates)
            }

            is Expression.In -> {
                val [operand, elements] = expression
                validateFunctions(operand, allowAggregates)
                elements.forEach { validateFunctions(it, allowAggregates) }
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                validateFunctions(operand, allowAggregates)
                validateFunctions(low, allowAggregates)
                validateFunctions(high, allowAggregates)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                validateFunctions(operand, allowAggregates)
                validateFunctions(pattern, allowAggregates)
                escape?.let { validateFunctions(it, allowAggregates) }
            }

            else -> {
                validateFunctionsComplexSecond(expression, allowAggregates)
            }
        }
    }

    private fun validateFunctionsComplexSecond(
        expression: Expression,
        allowAggregates: Boolean,
    ) {
        when (expression) {
            is Expression.Quantified -> {
                validateFunctions(expression.left, allowAggregates)
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                operand?.let { validateFunctions(it, allowAggregates) }
                whens.forEach { [condition, result] ->
                    validateFunctions(condition, allowAggregates)
                    validateFunctions(result, allowAggregates)
                }
                elseResult?.let { validateFunctions(it, allowAggregates) }
            }

            is Expression.Cast -> {
                validateFunctions(expression.operand, allowAggregates)
            }

            else -> {
                error("Handled by validateFunctions")
            }
        }
    }

    private fun validateScalarFunction(
        function: Expression.ScalarFunction,
        allowAggregates: Boolean,
    ) {
        val [rawName, arguments] = function
        val name = rawName.uppercase()
        if (name !in SCALAR_FUNCTIONS) throw Failure("Unknown function: $name")
        arguments.forEach { validateFunctions(it, allowAggregates) }
    }

    private fun validateFunction(
        function: Expression.Function,
        allowAggregates: Boolean,
    ) {
        val [rawName, functionArguments] = function
        val name = rawName.uppercase()
        if (!isAggregate(name)) throw Failure("Unknown function: $rawName")
        if (!allowAggregates) throw Failure("Aggregate function '$name' is not allowed here")
        validateAggregateShape(name, function)
        functionArguments.forEach { validateFunctions(it, allowAggregates) }
    }

    private fun validateAggregateShape(
        name: String,
        function: Expression.Function,
    ) {
        val [_, arguments, star] = function
        if (star) {
            if (name != COUNT) throw Failure("$name(*) is not supported")
        } else if (arguments.size != 1) {
            throw Failure("Aggregate $name expects one argument")
        }
    }

    private fun validateColumns(
        expression: Expression,
        schema: List<ColumnReference>,
        outer: Context?,
    ) {
        when (expression) {
            is Expression.Column -> {
                resolveColumn(expression, schema, outer)
            }

            is Expression.Function -> {
                expression.arguments.forEach { validateColumns(it, schema, outer) }
            }

            is Expression.ScalarFunction -> {
                expression.arguments.forEach { validateColumns(it, schema, outer) }
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                validateColumns(left, schema, outer)
                validateColumns(right, schema, outer)
            }

            is Expression.Not -> {
                validateColumns(expression.operand, schema, outer)
            }

            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Exists,
            is Expression.Subquery,
            -> {
                return
            }

            else -> {
                validateColumnsComplex(expression, schema, outer)
            }
        }
    }

    private fun validateColumnsComplex(
        expression: Expression,
        schema: List<ColumnReference>,
        outer: Context?,
    ) {
        when (expression) {
            is Expression.Minus -> {
                validateColumns(expression.operand, schema, outer)
            }

            is Expression.IsNull -> {
                validateColumns(expression.operand, schema, outer)
            }

            is Expression.In -> {
                val [operand, elements] = expression
                validateColumns(operand, schema, outer)
                elements.forEach { validateColumns(it, schema, outer) }
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                validateColumns(operand, schema, outer)
                validateColumns(low, schema, outer)
                validateColumns(high, schema, outer)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                validateColumns(operand, schema, outer)
                validateColumns(pattern, schema, outer)
                escape?.let { validateColumns(it, schema, outer) }
            }

            else -> {
                validateColumnsComplexSecond(expression, schema, outer)
            }
        }
    }

    private fun validateColumnsComplexSecond(
        expression: Expression,
        schema: List<ColumnReference>,
        outer: Context?,
    ) {
        when (expression) {
            is Expression.Quantified -> {
                validateColumns(expression.left, schema, outer)
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                operand?.let { validateColumns(it, schema, outer) }
                whens.forEach { [condition, result] ->
                    validateColumns(condition, schema, outer)
                    validateColumns(result, schema, outer)
                }
                elseResult?.let { validateColumns(it, schema, outer) }
            }

            is Expression.Cast -> {
                validateColumns(expression.operand, schema, outer)
            }

            else -> {
                error("Handled by validateColumns")
            }
        }
    }

    private fun resolveColumn(
        column: Expression.Column,
        schema: List<ColumnReference>,
        outer: Context?,
    ) {
        val [name, qualifier] = column
        val dummy = Row(List(schema.size) { Value.Null })
        context(schema, dummy, outer).resolve(name, qualifier)
    }

    private fun containsAggregate(expression: Expression): Boolean =
        when (expression) {
            is Expression.Function -> {
                val [name, arguments] = expression
                isAggregate(name) || arguments.any(::containsAggregate)
            }

            is Expression.ScalarFunction -> {
                expression.arguments.any(::containsAggregate)
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                containsAggregate(left) || containsAggregate(right)
            }

            is Expression.Not -> {
                containsAggregate(expression.operand)
            }

            is Expression.Column,
            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Exists,
            is Expression.Subquery,
            -> {
                false
            }

            else -> {
                containsAggregateComplex(expression)
            }
        }

    private fun containsAggregateComplex(expression: Expression): Boolean =
        when (expression) {
            is Expression.Minus -> {
                containsAggregate(expression.operand)
            }

            is Expression.IsNull -> {
                containsAggregate(expression.operand)
            }

            is Expression.In -> {
                val [operand, elements] = expression
                containsAggregate(operand) || elements.any(::containsAggregate)
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                listOf(operand, low, high).any(::containsAggregate)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                listOfNotNull(operand, pattern, escape).any(::containsAggregate)
            }

            is Expression.Quantified -> {
                containsAggregate(expression.left)
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                listOfNotNull(operand, elseResult).any(::containsAggregate) ||
                    whens.any { [condition, result] -> containsAggregate(condition) || containsAggregate(result) }
            }

            is Expression.Cast -> {
                containsAggregate(expression.operand)
            }

            is Expression.Function,
            is Expression.ScalarFunction,
            is Expression.Binary,
            is Expression.Not,
            is Expression.Column,
            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Exists,
            is Expression.Subquery,
            is Expression.Placeholder,
            -> {
                false
            }
        }

    private fun containsSubquery(expression: Expression): Boolean =
        when (expression) {
            is Expression.Exists, is Expression.Subquery -> {
                true
            }

            is Expression.Binary -> {
                val [left, _, right] = expression
                containsSubquery(left) || containsSubquery(right)
            }

            is Expression.Not -> {
                containsSubquery(expression.operand)
            }

            is Expression.Function -> {
                expression.arguments.any(::containsSubquery)
            }

            is Expression.ScalarFunction -> {
                expression.arguments.any(::containsSubquery)
            }

            is Expression.Column, is Expression.Literal, is Expression.DefaultValue -> {
                false
            }

            else -> {
                containsSubqueryComplex(expression)
            }
        }

    private fun containsSubqueryComplex(expression: Expression): Boolean =
        when (expression) {
            is Expression.Minus -> {
                containsSubquery(expression.operand)
            }

            is Expression.IsNull -> {
                containsSubquery(expression.operand)
            }

            is Expression.In -> {
                val [operand, elements, subquery] = expression
                subquery != null ||
                    containsSubquery(operand) ||
                    elements.any(::containsSubquery)
            }

            is Expression.Between -> {
                val [operand, low, high] = expression
                listOf(operand, low, high).any(::containsSubquery)
            }

            is Expression.Like -> {
                val [operand, pattern, escape] = expression
                listOfNotNull(operand, pattern, escape).any(::containsSubquery)
            }

            is Expression.Quantified -> {
                true
            }

            is Expression.Case -> {
                val [operand, whens, elseResult] = expression
                listOfNotNull(operand, elseResult).any(::containsSubquery) ||
                    whens.any { [condition, result] -> containsSubquery(condition) || containsSubquery(result) }
            }

            is Expression.Cast -> {
                containsSubquery(expression.operand)
            }

            is Expression.Exists,
            is Expression.Subquery,
            is Expression.Binary,
            is Expression.Not,
            is Expression.Function,
            is Expression.ScalarFunction,
            is Expression.Column,
            is Expression.Literal,
            is Expression.DefaultValue,
            is Expression.Placeholder,
            -> {
                false
            }
        }

    private fun schemaOf(
        table: Table,
        qualifier: String,
    ): List<ColumnReference> = table.columnNames.map { ColumnReference(it, qualifier) }

    private fun orderContext(
        names: List<String>,
        projected: Row,
        schema: List<ColumnReference>,
        source: Row?,
        outer: Context?,
    ): Context {
        val sourceValues = source?.values ?: List(schema.size) { Value.Null }
        return Context(names.map { ColumnReference(it) } + schema, Row(projected.values + sourceValues), outer, runner)
    }

    private fun orderValue(
        expression: Expression,
        projected: Row,
        evaluate: () -> Value,
    ): Value {
        val literal = expression as? Expression.Literal ?: return evaluate()
        val position = (literal.value as? Value.Integer)?.value ?: return evaluate()
        if (position < 1 || position > projected.values.size) {
            fail("ORDER BY position $position is not in select list")
        }
        return projected.values[(position - 1).toInt()]
    }

    private fun compareKeys(
        left: List<Value>,
        right: List<Value>,
    ): Int {
        val common = minOf(left.size, right.size)
        for (index in 0 until common) {
            val result = compare(left[index], right[index])
            if (result != 0) return result
        }
        return left.size.compareTo(right.size)
    }

    private fun compareKeys(
        left: List<Value>,
        right: List<Value>,
        orderBy: List<Statement.OrderItem>,
    ): Int {
        orderBy.indices.forEach { index ->
            val item = orderBy[index]
            val leftValue = left[index]
            val rightValue = right[index]
            val nullsFirst = item.nullsFirst
            if (nullsFirst != null && (leftValue is Value.Null || rightValue is Value.Null)) {
                val result = compareNulls(leftValue, rightValue, nullsFirst)
                if (result != 0) return result
            } else {
                val result = compare(leftValue, rightValue)
                if (result != 0) return if (item.descending) -result else result
            }
        }
        return 0
    }

    private fun compareNulls(
        left: Value,
        right: Value,
        nullsFirst: Boolean,
    ): Int =
        when {
            left is Value.Null && right is Value.Null -> 0
            left is Value.Null -> if (nullsFirst) -1 else 1
            right is Value.Null -> if (nullsFirst) 1 else -1
            else -> 0
        }

    private fun Expression.label(): String = if (this is Expression.Column) name else accept(Expression.Printer())

    private data class Output(
        val projected: Row,
        val first: Row?,
        val rows: List<Row>,
    )

    private data class Simulation(
        val table: Table,
        val original: List<Row>,
        val rows: MutableList<Row>,
    )

    private data class Change(
        val parentTable: Table,
        val referencedColumns: List<String>,
        val oldValues: List<Value>,
        val newValues: List<Value>,
    )

    private data class Part(
        val operator: String?,
        val all: Boolean,
        val rows: List<Row>,
    )

    private data class Term(
        val operator: String?,
        val all: Boolean,
        val rows: List<Row>,
    )

    private companion object {
        val AGGREGATES = setOf(COUNT, SUM, AVG, MIN, MAX)
        val SCALAR_FUNCTIONS =
            setOf(
                "UPPER",
                "LOWER",
                "LENGTH",
                "CHAR_LENGTH",
                "ABS",
                "COALESCE",
                "NULLIF",
                "SUBSTRING",
                "POSITION",
                "TRIM_BOTH",
                "TRIM_LEADING",
                "TRIM_TRAILING",
            )
    }
}
