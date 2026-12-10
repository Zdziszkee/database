package me.zdziszkee.database.execution

import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.CatalogState
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.frontend.ColumnType
import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.frontend.ast.ColumnRef
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.RowContext
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.frontend.ast.asPredicate
import me.zdziszkee.database.frontend.compareValues
import me.zdziszkee.database.storage.Row
import me.zdziszkee.database.storage.Value

private val EMPTY_CONTEXT = RowContext(emptyList(), Row(emptyList()))
private const val UNLIMITED = Int.MAX_VALUE
private const val WHERE = "WHERE"
private const val JOIN_ON = "JOIN ON"
private const val COUNT = "COUNT"
private const val SUM = "SUM"
private const val MIN = "MIN"
private const val MAX = "MAX"

internal class Executor(
    private val catalog: Catalog,
) {
    private var transaction: CatalogState? = null

    val inTransaction: Boolean get() = transaction != null

    fun execute(statement: Statement): Query =
        when (statement) {
            is Statement.Create -> create(statement)
            is Statement.CreateIndex -> createIndex(statement)
            is Statement.DropTable -> dropTable(statement)
            is Statement.DropIndex -> dropIndex(statement)
            is Statement.Insert -> insert(statement)
            is Statement.Select -> select(statement)
            is Statement.Update -> update(statement)
            is Statement.Delete -> delete(statement)
            is Statement.Begin -> begin()
            is Statement.Commit -> commit()
            is Statement.Rollback -> rollback()
        }

    private fun create(statement: Statement.Create): Query {
        catalog.createTable(statement.name, statement.columns.map { (name, type) -> Column(name, type) })
        return Command("Table '${statement.name}' created")
    }

    private fun createIndex(statement: Statement.CreateIndex): Query {
        catalog.createIndex(statement.name, statement.table, statement.columns)
        return Command("Index '${statement.name}' created")
    }

    private fun dropTable(statement: Statement.DropTable): Query {
        catalog.dropTable(statement.name)
        return Command("Table '${statement.name}' dropped")
    }

    private fun dropIndex(statement: Statement.DropIndex): Query {
        catalog.dropIndex(statement.name)
        return Command("Index '${statement.name}' dropped")
    }

    private fun insert(statement: Statement.Insert): Query {
        val table = catalog.table(statement.table)
        rejectDuplicateColumns(statement.columns)
        val targetColumns = targetColumns(table, statement.columns)
        val prepared = statement.rows.map { expressions -> prepareRow(table, targetColumns, expressions) }
        prepared.forEach(table::addRow)
        return Command("${prepared.size} row(s) inserted")
    }

    private fun rejectDuplicateColumns(columns: List<String>?) {
        if (columns == null) return
        val duplicate = columns.groupBy { it.lowercase() }.entries.firstOrNull { it.value.size > 1 }
        if (duplicate != null) throw SqlException("Duplicate column: ${duplicate.value.first()}")
    }

    private fun targetColumns(
        table: Table,
        columns: List<String>?,
    ): List<Int> =
        columns?.map { name ->
            val index = table.columns.indexOfFirst { it.name.equals(name, ignoreCase = true) }
            if (index < 0) throw SqlException("Unknown column: $name")
            index
        } ?: table.columns.indices.toList()

    private fun prepareRow(
        table: Table,
        targetColumns: List<Int>,
        expressions: List<Expression>,
    ): Row {
        if (expressions.size != targetColumns.size) {
            throw SqlException("Expected ${targetColumns.size} values, got ${expressions.size}")
        }
        val values = MutableList<Value>(table.columns.size) { Value.Null }
        expressions.forEachIndexed { position, expression ->
            validateColumns(expression, emptyList())
            validateFunctions(expression, allowAggregates = false)
            val column = table.columns[targetColumns[position]]
            values[targetColumns[position]] = coerce(expression.evaluate(EMPTY_CONTEXT), column)
        }
        return Row(values)
    }

    private fun update(statement: Statement.Update): Query {
        val table = catalog.table(statement.table)
        val assignments = assignments(table, statement.assignments)
        val schema = schemaOf(table, table.name)
        statement.assignments.forEach {
            validateFunctions(it.value, allowAggregates = false)
            validateColumns(it.value, schema)
        }
        statement.where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema)
        }
        val pending = mutableListOf<Pair<Int, Row>>()
        for (position in table.rows.indices) {
            val row = table.rows[position]
            val context = RowContext(schema, row)
            val matches = statement.where?.let { it.evaluate(context).asPredicate(WHERE) } ?: true
            if (!matches) continue
            val values = row.values.toMutableList()
            assignments.forEach { (index, expression) ->
                values[index] = coerce(expression.evaluate(context), table.columns[index])
            }
            pending += position to Row(values)
        }
        pending.forEach { (position, row) -> table.updateRow(position, row) }
        return Command("${pending.size} row(s) updated")
    }

    private fun assignments(
        table: Table,
        assignments: List<Statement.Assignment>,
    ): List<Pair<Int, Expression>> =
        assignments.map { assignment ->
            val index = table.columns.indexOfFirst { it.name.equals(assignment.column, ignoreCase = true) }
            if (index < 0) throw SqlException("Unknown column: ${assignment.column}")
            index to assignment.value
        }

    private fun delete(statement: Statement.Delete): Query {
        val table = catalog.table(statement.table)
        val schema = schemaOf(table, table.name)
        statement.where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema)
        }
        val deleted =
            table.deleteWhere { row ->
                statement.where?.let { it.evaluate(RowContext(schema, row)).asPredicate(WHERE) } ?: true
            }
        return Command("$deleted row(s) deleted")
    }

    private fun begin(): Query {
        if (transaction != null) throw SqlException("Transaction already in progress")
        transaction = catalog.snapshot()
        return Command("Transaction started")
    }

    private fun commit(): Query {
        if (transaction == null) throw SqlException("No transaction in progress")
        transaction = null
        return Command("Transaction committed")
    }

    private fun rollback(): Query {
        val state = transaction ?: throw SqlException("No transaction in progress")
        catalog.restore(state)
        transaction = null
        return Command("Transaction rolled back")
    }

    private fun coerce(
        value: Value,
        column: Column,
    ): Value =
        when {
            value is Value.Null -> value
            column.type == ColumnType.INT && value is Value.Int -> value
            column.type == ColumnType.TEXT && value is Value.Text -> value
            column.type == ColumnType.BOOL && value is Value.Bool -> value
            else -> throw SqlException("Column '${column.name}' expects ${column.type}, got $value")
        }

    private fun select(statement: Statement.Select): Query {
        val (schema, joinedRows) = joinedSource(statement.from, statement.joins)
        val names = mutableListOf<String>()
        val projectors = mutableListOf<(RowContext) -> Value>()
        statement.projection.forEach { item ->
            when (item) {
                Statement.Item.Star -> {
                    schema.forEachIndexed { index, ref ->
                        names += ref.name
                        projectors += { context -> context.row.values[index] }
                    }
                }

                is Statement.Item.Expr -> {
                    names += item.alias ?: item.expression.label()
                    projectors += { context -> item.expression.evaluate(context) }
                }
            }
        }
        validateSelect(statement, schema, names)
        val filtered =
            if (statement.where == null) {
                snapshotSourceRows(statement, joinedRows)
            } else {
                val where = statement.where
                snapshotSourceRows(statement, joinedRows).filter { row ->
                    where.evaluate(RowContext(schema, row)).asPredicate(WHERE)
                }
            }
        val aggregated =
            statement.groupBy.isNotEmpty() ||
                statement.projection.any { it is Statement.Item.Expr && containsAggregate(it.expression) }
        return if (aggregated) {
            aggregate(statement, schema, filtered.toList(), names)
        } else {
            project(statement, schema, filtered, names, projectors)
        }
    }

    private fun validateSelect(
        statement: Statement.Select,
        schema: List<ColumnRef>,
        names: List<String>,
    ) {
        val orderSchema = names.map { ColumnRef(it) } + schema
        statement.projection.filterIsInstance<Statement.Item.Expr>().forEach {
            validateFunctions(it.expression)
            validateColumns(it.expression, schema)
        }
        statement.where?.let {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema)
        }
        statement.groupBy.forEach {
            validateFunctions(it, allowAggregates = false)
            validateColumns(it, schema)
        }
        statement.orderBy.forEach {
            validateFunctions(it.expression)
            validateColumns(it.expression, orderSchema)
        }
    }

    private fun snapshotSourceRows(
        statement: Statement.Select,
        joinedRows: Sequence<Row>,
    ): Sequence<Row> {
        if (statement.joins.isNotEmpty()) return joinedRows
        val table = catalog.table(statement.from.name)
        val lookup = chooseIndex(table, catalog.indexes(), statement.where)
        val indexed = lookup?.let { table.indexLookup(it.indexName, it.key)?.toList() }
        return (indexed ?: table.rows.toList()).asSequence()
    }

    private fun project(
        statement: Statement.Select,
        schema: List<ColumnRef>,
        rows: Sequence<Row>,
        names: List<String>,
        projectors: List<(RowContext) -> Value>,
    ): Query {
        if (statement.orderBy.isEmpty()) {
            val projected =
                Project(rows.iterator()) { row ->
                    val context = RowContext(schema, row)
                    Row(projectors.map { it(context) })
                }
            return Rows(names, Take(projected, statement.limit ?: UNLIMITED))
        }
        val mapped =
            rows.map { row ->
                val context = RowContext(schema, row)
                val projected = Row(projectors.map { it(context) })
                val orderContext = orderContext(names, projected, schema, row)
                projected to statement.orderBy.map { it.expression.evaluate(orderContext) }
            }
        val keyed = mapped.toList()
        val sorted = keyed.sortedWith { a, b -> compareKeys(a.second, b.second, statement.orderBy) }.map { it.first }
        return Rows(names, Take(sorted.iterator(), statement.limit ?: UNLIMITED))
    }

    private fun aggregate(
        statement: Statement.Select,
        schema: List<ColumnRef>,
        rows: List<Row>,
        names: List<String>,
    ): Query {
        val expressions =
            statement.projection.map { item ->
                when (item) {
                    is Statement.Item.Expr -> item.expression
                    Statement.Item.Star -> throw SqlException("Cannot use * together with GROUP BY or aggregate functions")
                }
            }
        expressions.forEach { validateGrouped(it, statement.groupBy) }

        val groups = LinkedHashMap<List<Value>, MutableList<Row>>()
        if (statement.groupBy.isEmpty()) {
            groups[emptyList()] = rows.toMutableList()
        } else {
            rows.forEach { row ->
                val context = RowContext(schema, row)
                val key = statement.groupBy.map { it.evaluate(context) }
                groups.getOrPut(key) { mutableListOf() }.add(row)
            }
        }

        val outputs =
            groups.values.map { groupRows ->
                val first = groupRows.firstOrNull()
                val firstContext = if (first == null) EMPTY_CONTEXT else RowContext(schema, first)
                GroupOutput(
                    Row(expressions.map { evaluateGrouped(it, groupRows, schema, firstContext) }),
                    first,
                    groupRows,
                )
            }
        val sorted =
            if (statement.orderBy.isEmpty()) {
                outputs.map { it.projected }
            } else {
                sortGroups(statement, schema, names, outputs)
            }
        return Rows(names, Take(sorted.iterator(), statement.limit ?: UNLIMITED))
    }

    private fun sortGroups(
        statement: Statement.Select,
        schema: List<ColumnRef>,
        names: List<String>,
        outputs: List<GroupOutput>,
    ): List<Row> {
        val aliases = names.toSet()
        statement.orderBy.forEach { validateGrouped(it.expression, statement.groupBy, aliases) }
        val keyed =
            outputs.map { output ->
                val context = orderContext(names, output.projected, schema, output.first)
                output.projected to
                    statement.orderBy.map { evaluateGrouped(it.expression, output.rows, schema, context) }
            }
        return keyed
            .sortedWith { a, b -> compareKeys(a.second, b.second, statement.orderBy) }
            .map { it.first }
    }

    private fun evaluateGrouped(
        expression: Expression,
        groupRows: List<Row>,
        schema: List<ColumnRef>,
        firstContext: RowContext,
    ): Value =
        when (expression) {
            is Expression.Function -> {
                aggregateValue(expression, groupRows, schema)
            }

            is Expression.Literal -> {
                expression.value
            }

            is Expression.Column -> {
                expression.evaluate(firstContext)
            }

            is Expression.Binary -> {
                val binary =
                    Expression.Binary(
                        Expression.Literal(evaluateGrouped(expression.left, groupRows, schema, firstContext)),
                        expression.operator,
                        Expression.Literal(evaluateGrouped(expression.right, groupRows, schema, firstContext)),
                    )
                binary.evaluate(EMPTY_CONTEXT)
            }

            is Expression.Not -> {
                val not =
                    Expression.Not(
                        Expression.Literal(evaluateGrouped(expression.operand, groupRows, schema, firstContext)),
                    )
                not.evaluate(EMPTY_CONTEXT)
            }
        }

    private fun aggregateValue(
        function: Expression.Function,
        groupRows: List<Row>,
        schema: List<ColumnRef>,
    ): Value {
        val name = function.name.uppercase()
        return if (function.star) countStar(name, groupRows) else aggregateArgument(name, function, groupRows, schema)
    }

    private fun countStar(
        name: String,
        groupRows: List<Row>,
    ): Value {
        if (name != COUNT) throw SqlException("$name(*) is not supported")
        return Value.Int(groupRows.size)
    }

    private fun aggregateArgument(
        name: String,
        function: Expression.Function,
        groupRows: List<Row>,
        schema: List<ColumnRef>,
    ): Value {
        if (function.arguments.size != 1) throw SqlException("Aggregate $name expects one argument")
        val values =
            groupRows
                .map { function.arguments.single().evaluate(RowContext(schema, it)) }
                .filter { it !is Value.Null }
        return when (name) {
            COUNT -> Value.Int(values.size)
            SUM -> sum(values)
            MIN -> values.minWithOrNull(Comparator { a, b -> compareValues(a, b) }) ?: Value.Null
            MAX -> values.maxWithOrNull(Comparator { a, b -> compareValues(a, b) }) ?: Value.Null
            else -> throw SqlException("Unknown function: $name")
        }
    }

    private fun sum(values: List<Value>): Value {
        if (values.isEmpty()) return Value.Null
        var total = 0L
        values.forEach { value ->
            if (value !is Value.Int) throw SqlException("SUM requires INT values, got $value")
            total = Math.addExact(total, value.value.toLong())
        }
        if (total > Int.MAX_VALUE || total < Int.MIN_VALUE) throw SqlException("SUM overflowed INT")
        return Value.Int(total.toInt())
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
                validateGroupColumn(expression, groupBy, aliases)
            }

            is Expression.Binary -> {
                validateGrouped(expression.left, groupBy, aliases)
                validateGrouped(expression.right, groupBy, aliases)
            }

            is Expression.Not -> {
                validateGrouped(expression.operand, groupBy, aliases)
            }

            is Expression.Literal -> {
                return
            }
        }
    }

    private fun validateAggregate(expression: Expression.Function) {
        if (!isAggregate(expression.name)) throw SqlException("Unknown function: ${expression.name}")
        expression.arguments.forEach {
            if (containsAggregate(it)) throw SqlException("Nested aggregate functions are not allowed")
        }
    }

    private fun validateGroupColumn(
        column: Expression.Column,
        groupBy: List<Expression>,
        aliases: Set<String>,
    ) {
        val aliased = column.qualifier == null && aliases.any { it.equals(column.name, ignoreCase = true) }
        if (!aliased && groupBy.none { sameExpression(it, column) }) {
            throw SqlException("Column '${column.name}' must appear in GROUP BY or be used in an aggregate function")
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
            else -> false
        }

    private fun sameColumn(
        left: Expression.Column,
        right: Expression.Column,
    ): Boolean =
        left.name.equals(right.name, ignoreCase = true) &&
            (
                left.qualifier == null ||
                    right.qualifier == null ||
                    left.qualifier.equals(right.qualifier, ignoreCase = true)
            )

    private fun sameFunction(
        left: Expression.Function,
        right: Expression.Function,
    ): Boolean =
        left.name.equals(right.name, ignoreCase = true) &&
            left.star == right.star &&
            left.arguments.size == right.arguments.size &&
            left.arguments.zip(right.arguments).all { (a, b) -> sameExpression(a, b) }

    private fun sameBinary(
        left: Expression.Binary,
        right: Expression.Binary,
    ): Boolean =
        left.operator == right.operator &&
            sameExpression(left.left, right.left) &&
            sameExpression(left.right, right.right)

    private fun isAggregate(name: String): Boolean = name.uppercase() in AGGREGATES

    private fun validateFunctions(
        expression: Expression,
        allowAggregates: Boolean = true,
    ) {
        when (expression) {
            is Expression.Function -> {
                validateFunction(expression, allowAggregates)
            }

            is Expression.Binary -> {
                validateFunctions(expression.left, allowAggregates)
                validateFunctions(expression.right, allowAggregates)
            }

            is Expression.Not -> {
                validateFunctions(expression.operand, allowAggregates)
            }

            is Expression.Column, is Expression.Literal -> {
                return
            }
        }
    }

    private fun validateFunction(
        function: Expression.Function,
        allowAggregates: Boolean,
    ) {
        val name = function.name.uppercase()
        if (!isAggregate(name)) throw SqlException("Unknown function: ${function.name}")
        if (!allowAggregates) throw SqlException("Aggregate function '$name' is not allowed here")
        validateAggregateShape(name, function)
        function.arguments.forEach { validateFunctions(it, allowAggregates) }
    }

    private fun validateAggregateShape(
        name: String,
        function: Expression.Function,
    ) {
        if (function.star) {
            if (name != COUNT) throw SqlException("$name(*) is not supported")
        } else if (function.arguments.size != 1) {
            throw SqlException("Aggregate $name expects one argument")
        }
    }

    private fun validateColumns(
        expression: Expression,
        schema: List<ColumnRef>,
    ) {
        when (expression) {
            is Expression.Column -> {
                resolveColumn(expression, schema)
            }

            is Expression.Function -> {
                expression.arguments.forEach { validateColumns(it, schema) }
            }

            is Expression.Binary -> {
                validateColumns(expression.left, schema)
                validateColumns(expression.right, schema)
            }

            is Expression.Not -> {
                validateColumns(expression.operand, schema)
            }

            is Expression.Literal -> {
                return
            }
        }
    }

    private fun resolveColumn(
        column: Expression.Column,
        schema: List<ColumnRef>,
    ) {
        val context = RowContext(schema, Row(List(schema.size) { Value.Null }))
        context.resolve(column.name, column.qualifier)
    }

    private fun containsAggregate(expression: Expression): Boolean =
        when (expression) {
            is Expression.Function -> isAggregate(expression.name) || expression.arguments.any(::containsAggregate)
            is Expression.Binary -> containsAggregate(expression.left) || containsAggregate(expression.right)
            is Expression.Not -> containsAggregate(expression.operand)
            is Expression.Column, is Expression.Literal -> false
        }

    private fun joinedSource(
        from: Statement.TableRef,
        joins: List<Statement.Join>,
    ): Pair<List<ColumnRef>, Sequence<Row>> {
        val first = catalog.table(from.name)
        var schema = schemaOf(first, from.alias ?: first.name)
        var rows: Sequence<Row> = first.rows.toList().asSequence()
        joins.forEach { join ->
            val right = catalog.table(join.table.name)
            val rightSchema = schemaOf(right, join.table.alias ?: right.name)
            val combinedSchema = schema + rightSchema
            validateColumns(join.on, combinedSchema)
            validateFunctions(join.on, allowAggregates = false)
            val rightRows = right.rows.toList()
            rows =
                rows.flatMap { left ->
                    rightRows.asSequence().mapNotNull { rightRow ->
                        val combined = Row(left.values + rightRow.values)
                        if (join.on.evaluate(RowContext(combinedSchema, combined)).asPredicate(JOIN_ON)) combined else null
                    }
                }
            schema = combinedSchema
        }
        return schema to rows
    }

    private fun schemaOf(
        table: Table,
        qualifier: String,
    ): List<ColumnRef> = table.columnNames.map { ColumnRef(it, qualifier) }

    private fun orderContext(
        names: List<String>,
        projected: Row,
        schema: List<ColumnRef>,
        source: Row?,
    ): RowContext {
        val sourceValues = source?.values ?: List(schema.size) { Value.Null }
        return RowContext(names.map { ColumnRef(it) } + schema, Row(projected.values + sourceValues))
    }

    private fun compareKeys(
        left: List<Value>,
        right: List<Value>,
        orderBy: List<Statement.OrderItem>,
    ): Int {
        orderBy.indices.forEach { index ->
            val result = compareValues(left[index], right[index])
            if (result != 0) return if (orderBy[index].descending) -result else result
        }
        return 0
    }

    private fun Expression.label(): String = if (this is Expression.Column) name else accept(Expression.Printer())

    private data class GroupOutput(
        val projected: Row,
        val first: Row?,
        val rows: List<Row>,
    )

    private companion object {
        val AGGREGATES = setOf(COUNT, SUM, MIN, MAX)
    }
}
