package me.zdziszkee.database.api

import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.ForeignKey
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.catalog.Trigger
import me.zdziszkee.database.catalog.View
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.frontend.syntax.identifierToSql
import me.zdziszkee.database.frontend.syntax.toSql
import me.zdziszkee.database.storage.Value

internal object Dump {
    private const val HEADER = "-- database dump v1"

    fun render(catalog: Catalog): String =
        buildString {
            appendLine(HEADER)
            val tables = catalog.tables().toList()
            tables.forEach { table -> appendLine(createTable(table)) }
            tables.forEach { table ->
                foreignKeys(table).forEachIndexed { index, foreignKey ->
                    appendLine(foreignKey(table, foreignKey, index))
                }
            }
            catalog.indexes().forEach { [name, indexedTable, columns, unique] ->
                val table = catalog.tableOrNull(indexedTable)?.name ?: indexedTable
                val uniqueSql = if (unique) "UNIQUE " else ""
                appendLine(
                    "CREATE ${uniqueSql}INDEX ${identifierToSql(name)} ON ${identifierToSql(table)} (${columns.joinToString(", ") {
                        identifierToSql(it)
                    }});",
                )
            }
            catalog.triggers().forEach { trigger -> appendLine(trigger(trigger)) }
            catalog.views().forEach { view -> appendLine(view(view)) }
            tables.forEach { table ->
                if (table.rows.isNotEmpty()) {
                    val rows = table.rows.joinToString(", ") { row -> "(${row.values.joinToString(", ") { it.toSql() }})" }
                    appendLine("INSERT INTO ${identifierToSql(table.name)} VALUES $rows;")
                }
            }
        }

    private fun createTable(table: Table): String {
        val elements = mutableListOf<String>()
        val primaryKey = primaryKeyColumns(table)
        val namedPrimaryKey = namedPrimaryKeyEntry(table, primaryKey)
        val inlineUnique = inlineUniqueColumns(table)
        table.columns.forEach { column -> elements += column(column, primaryKey, namedPrimaryKey, inlineUnique) }
        namedPrimaryKey?.let { entry ->
            elements += "CONSTRAINT ${identifierToSql(entry.key)} PRIMARY KEY (${primaryKey.joinToString(", ") { identifierToSql(it) }})"
        }
        if (namedPrimaryKey == null && primaryKey.size > 1) {
            elements += "PRIMARY KEY (${primaryKey.joinToString(", ") { identifierToSql(it) }})"
        }
        elements += namedUnique(table)
        elements += unnamedUnique(table)
        elements += namedCheck(table)
        elements += tableCheck(table)
        return "CREATE TABLE ${identifierToSql(table.name)} (${elements.joinToString(", ")});"
    }

    private fun column(
        column: Column,
        primaryKey: List<String>,
        namedPrimaryKey: Map.Entry<String, Statement.TableConstraint>?,
        inlineUnique: Set<String>,
    ): String {
        val [name, type, notNull, _, _, default, check, _] = column
        val inlinePrimaryKey =
            namedPrimaryKey == null &&
                primaryKey.size == 1 &&
                primaryKey.single().equals(name, ignoreCase = true)
        return buildString {
            append("${identifierToSql(name)} $type")
            if (notNull) append(" NOT NULL")
            if (inlinePrimaryKey) append(" PRIMARY KEY")
            if (name.lowercase() in inlineUnique) append(" UNIQUE")
            default?.let { append(" DEFAULT ").append(expressionToSql(it)) }
            check?.let { append(" CHECK (").append(expressionToSql(it)).append(")") }
        }
    }

    private fun primaryKeyColumns(table: Table): List<String> {
        val fromTable = table.primaryKeyColumns ?: emptyList()
        val fromColumns = table.columns.filter { it.primaryKey }.map { it.name }
        return (fromTable + fromColumns).distinctBy { it.lowercase() }
    }

    private fun namedPrimaryKeyEntry(
        table: Table,
        primaryKey: List<String>,
    ): Map.Entry<String, Statement.TableConstraint>? =
        table.namedConstraints.entries.firstOrNull { entry ->
            val constraint = entry.value
            constraint is Statement.TableConstraint.PrimaryKey &&
                equal(constraint.columns, primaryKey)
        }

    private fun inlineUniqueColumns(table: Table): Set<String> {
        val namedSets = namedUniqueColumnSets(table)
        return uniqueColumnSets(table)
            .filter { set -> set.size == 1 && key(set) !in namedSets }
            .map { it.single().lowercase() }
            .toSet()
    }

    private fun namedUniqueColumnSets(table: Table): Set<String> =
        table.namedConstraints.values
            .filterIsInstance<Statement.TableConstraint.Unique>()
            .map { key(it.columns) }
            .toSet()

    private fun namedUnique(table: Table): List<String> =
        table.namedConstraints.entries.mapNotNull { [constraintName, tableConstraint] ->
            (tableConstraint as? Statement.TableConstraint.Unique)?.let { constraint ->
                "CONSTRAINT ${identifierToSql(constraintName)} UNIQUE (${constraint.columns.joinToString(", ") { identifierToSql(it) }})"
            }
        }

    private fun unnamedUnique(table: Table): List<String> {
        val namedSets = namedUniqueColumnSets(table)
        return uniqueColumnSets(table)
            .filter { set -> set.size > 1 && key(set) !in namedSets }
            .map { set -> "UNIQUE (${set.joinToString(", ") { identifierToSql(it) }})" }
    }

    private fun namedCheck(table: Table): List<String> =
        table.namedConstraints.entries.mapNotNull { [constraintName, tableConstraint] ->
            (tableConstraint as? Statement.TableConstraint.Check)?.let { constraint ->
                "CONSTRAINT ${identifierToSql(constraintName)} CHECK (${expressionToSql(constraint.expression)})"
            }
        }

    private fun tableCheck(table: Table): List<String> {
        val columnChecks = table.columns.mapNotNull { it.check?.let(::expressionToSql) }.toSet()
        val namedChecks =
            table.namedConstraints.values
                .filterIsInstance<Statement.TableConstraint.Check>()
                .map { expressionToSql(it.expression) }
                .toSet()
        return table.checks
            .map { expressionToSql(it) }
            .filter { it !in columnChecks && it !in namedChecks }
            .distinct()
            .map { "CHECK ($it)" }
    }

    private fun uniqueColumnSets(table: Table): List<List<String>> {
        val sets = table.uniqueSets + table.columns.filter { it.unique }.map { listOf(it.name) }
        return sets.distinctBy { key(it) }
    }

    private fun key(columns: List<String>): String = columns.map { it.lowercase() }.sorted().joinToString(" ")

    private fun equal(
        left: List<String>,
        right: List<String>,
    ): Boolean = left.size == right.size && left.zip(right).all { [a, b] -> a.equals(b, ignoreCase = true) }

    private fun foreignKeys(table: Table): List<ForeignKey> {
        val fromColumns =
            table.columns.mapNotNull { [name, _, _, _, _, _, _, references] ->
                references?.copy(columns = listOf(name))
            }
        return (table.foreignKeys + fromColumns).distinctBy { [columns, referencedTable, referencedColumns, onDelete, onUpdate, _] ->
            listOf(
                columns.joinToString(",") { it.lowercase() },
                referencedTable.lowercase(),
                referencedColumns.joinToString(",") { it.lowercase() },
                onDelete.name,
                onUpdate.name,
            ).joinToString("|")
        }
    }

    private fun foreignKey(
        table: Table,
        foreignKey: ForeignKey,
        index: Int,
    ): String {
        val [columns, referencedTable, referencedColumns, onDeleteAction, onUpdateAction, foreignKeyName] = foreignKey
        val name = foreignKeyName ?: "foreign_key_${table.name}_$index"
        val onDelete = clause("ON DELETE", onDeleteAction.name)
        val onUpdate = clause("ON UPDATE", onUpdateAction.name)
        return "ALTER TABLE ${identifierToSql(table.name)} ADD CONSTRAINT ${identifierToSql(name)} FOREIGN KEY " +
            "(${columns.joinToString(", ") { identifierToSql(it) }}) REFERENCES ${identifierToSql(referencedTable)} " +
            "(${referencedColumns.joinToString(", ") { identifierToSql(it) }})$onDelete$onUpdate;"
    }

    private fun clause(
        prefix: String,
        action: String,
    ): String {
        if (action == Statement.ReferentialAction.NO_ACTION.name) return ""
        val sqlAction =
            when (action) {
                Statement.ReferentialAction.SET_NULL.name -> "SET NULL"
                Statement.ReferentialAction.SET_DEFAULT.name -> "SET DEFAULT"
                else -> action
            }
        return " $prefix $sqlAction"
    }

    private fun trigger(trigger: Trigger): String {
        val [name, timing, event, table, columns, condition, body] = trigger
        val eventSql =
            if (event == Statement.TriggerEvent.UPDATE && columns != null) {
                "UPDATE OF ${columns.joinToString(", ")}"
            } else {
                event.name
            }
        val whenSql = condition?.let { " WHEN ${expressionToSql(it)}" } ?: ""
        val bodySql =
            if (body.isEmpty()) {
                ""
            } else {
                " ${body.joinToString(" ") { statementSql(it) + ";" }}"
            }
        return "CREATE TRIGGER $name $timing $eventSql ON $table FOR EACH ROW$whenSql BEGIN$bodySql END;"
    }

    private fun statementSql(statement: Statement): String =
        when (statement) {
            is Statement.Insert -> insertSql(statement)
            is Statement.Query -> statement.toSql()
            is Statement.Update -> updateSql(statement)
            is Statement.Delete -> deleteSql(statement)
            else -> error("Unsupported statement in trigger body: $statement")
        }

    private fun insertSql(statement: Statement.Insert): String {
        val [table, columns, rows, query, _, _, replace] = statement
        val verb = if (replace) "REPLACE" else "INSERT"
        val columnList = columns?.let { " (${it.joinToString(", ")})" } ?: ""
        return if (query != null) {
            "$verb INTO $table$columnList ${query.toSql()}"
        } else {
            val values = rows.joinToString(", ") { row -> "(${row.joinToString(", ") { expressionToSql(it) }})" }
            "$verb INTO $table$columnList VALUES $values"
        }
    }

    private fun updateSql(statement: Statement.Update): String {
        val [table, assignments, where, alias] = statement
        val aliasSql = alias?.let { " $it" } ?: ""
        val assignmentsSql = assignments.joinToString(", ") { [column, value] -> "$column = ${expressionToSql(value)}" }
        val whereSql = where?.let { " WHERE ${expressionToSql(it)}" } ?: ""
        return "UPDATE $table$aliasSql SET $assignmentsSql$whereSql"
    }

    private fun deleteSql(statement: Statement.Delete): String {
        val [table, where, alias] = statement
        val aliasSql = alias?.let { " $it" } ?: ""
        val whereSql = where?.let { " WHERE ${expressionToSql(it)}" } ?: ""
        return "DELETE FROM $table$aliasSql$whereSql"
    }

    private fun view(view: View): String {
        val [name, query, columns] = view
        val columnList = columns?.let { " (${it.joinToString(", ") { identifierToSql(it) }})" } ?: ""
        return "CREATE VIEW ${identifierToSql(name)}$columnList AS ${query.toSql()};"
    }

    private fun expressionToSql(expression: Expression): String =
        when (expression) {
            is Expression.Literal -> {
                expression.value.toSql()
            }

            is Expression.Column -> {
                columnExpression(expression)
            }

            is Expression.Function -> {
                function(expression)
            }

            is Expression.Binary -> {
                val [left, operator, right] = expression
                "(${expressionToSql(left)} ${operator.symbol} ${expressionToSql(right)})"
            }

            is Expression.Not -> {
                "NOT (${expressionToSql(expression.operand)})"
            }

            is Expression.DefaultValue -> {
                "DEFAULT"
            }

            is Expression.Placeholder -> {
                "?"
            }

            else -> {
                expressionToSqlComplex(expression)
            }
        }

    private fun expressionToSqlComplex(expression: Expression): String =
        when (expression) {
            is Expression.Minus -> {
                "(-${expressionToSql(expression.operand)})"
            }

            is Expression.IsNull -> {
                isNull(expression)
            }

            is Expression.In -> {
                inSql(expression)
            }

            is Expression.Between -> {
                between(expression)
            }

            is Expression.Like -> {
                like(expression)
            }

            is Expression.Exists -> {
                "EXISTS (${expression.query.toSql()})"
            }

            is Expression.Subquery -> {
                "(${expression.query.toSql()})"
            }

            is Expression.Quantified -> {
                val [left, operator, quantifier, query] = expression
                "(${expressionToSql(left)} ${operator.symbol} " +
                    "${quantifier.name} (${query.toSql()}))"
            }

            is Expression.Case -> {
                case(expression)
            }

            is Expression.Cast -> {
                val [operand, target] = expression
                "CAST(${expressionToSql(operand)} AS $target)"
            }

            is Expression.ScalarFunction -> {
                scalarFunction(expression)
            }

            else -> {
                error("Handled by expressionToSql")
            }
        }

    private fun isNull(expression: Expression.IsNull): String {
        val [operand, isNegated] = expression
        val negated = if (isNegated) "NOT " else ""
        return "(${expressionToSql(operand)} IS ${negated}NULL)"
    }

    private fun between(expression: Expression.Between): String {
        val [operand, low, high, isNegated] = expression
        val negated = if (isNegated) "NOT " else ""
        return "(${expressionToSql(operand)} ${negated}BETWEEN ${expressionToSql(low)} " +
            "AND ${expressionToSql(high)})"
    }

    private fun like(expression: Expression.Like): String {
        val [operand, pattern, escapeExpression, isNegated] = expression
        val negated = if (isNegated) "NOT " else ""
        val escape = escapeExpression?.let { " ESCAPE ${expressionToSql(it)}" } ?: ""
        return "(${expressionToSql(operand)} ${negated}LIKE ${expressionToSql(pattern)}$escape)"
    }

    private fun columnExpression(expression: Expression.Column): String {
        val [name, qualifier] = expression
        return if (qualifier == null) identifierToSql(name) else "${identifierToSql(qualifier)}.${identifierToSql(name)}"
    }

    private fun function(expression: Expression.Function): String {
        val [name, functionArguments, star, distinct] = expression
        val arguments =
            if (star) {
                "*"
            } else {
                val rendered = functionArguments.joinToString(", ") { expressionToSql(it) }
                if (distinct) "DISTINCT $rendered" else rendered
            }
        return "${identifierToSql(name.uppercase())}($arguments)"
    }

    private fun inSql(expression: Expression.In): String {
        val [operandExpression, elements, subquery, isNegated] = expression
        val negated = if (isNegated) "NOT " else ""
        val operand = expressionToSql(operandExpression)
        return if (subquery != null) {
            "($operand ${negated}IN (${subquery.toSql()}))"
        } else {
            val rendered = elements.joinToString(", ") { expressionToSql(it) }
            "($operand ${negated}IN ($rendered))"
        }
    }

    private fun case(expression: Expression.Case): String =
        buildString {
            val [operand, whens, elseResult] = expression
            append("CASE")
            operand?.let {
                append(" ")
                append(expressionToSql(it))
            }
            whens.forEach { [condition, result] ->
                append(" WHEN ")
                append(expressionToSql(condition))
                append(" THEN ")
                append(expressionToSql(result))
            }
            elseResult?.let {
                append(" ELSE ")
                append(expressionToSql(it))
            }
            append(" END")
        }

    private fun scalarFunction(expression: Expression.ScalarFunction): String {
        val [rawName, arguments] = expression
        return when (val name = rawName.uppercase()) {
            "SUBSTRING" -> substring(arguments)
            "POSITION" -> position(arguments)
            "TRIM_BOTH", "TRIM_LEADING", "TRIM_TRAILING" -> trim(name, arguments)
            else -> "${identifierToSql(name)}(${arguments.joinToString(", ") { expressionToSql(it) }})"
        }
    }

    private fun substring(arguments: List<Expression>): String {
        if (arguments.size < 2) return "SUBSTRING(${arguments.joinToString(", ") { expressionToSql(it) }})"
        return buildString {
            append("SUBSTRING(")
            append(expressionToSql(arguments[0]))
            append(" FROM ")
            append(expressionToSql(arguments[1]))
            if (arguments.size > 2) {
                append(" FOR ")
                append(expressionToSql(arguments[2]))
            }
            append(")")
        }
    }

    private fun position(arguments: List<Expression>): String {
        if (arguments.size != 2) return "POSITION(${arguments.joinToString(", ") { expressionToSql(it) }})"
        return "POSITION(${expressionToSql(arguments[0])} IN ${expressionToSql(arguments[1])})"
    }

    private fun trim(
        name: String,
        arguments: List<Expression>,
    ): String {
        if (arguments.size != 2) return "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
        val mode = name.removePrefix("TRIM_")
        return "TRIM($mode ${expressionToSql(arguments[0])} FROM ${expressionToSql(arguments[1])})"
    }

    private fun Value.toSql(): String =
        when (this) {
            is Value.Integer -> value.toString()
            is Value.Decimal -> value.toPlainString()
            is Value.Real -> value.toString()
            is Value.Text -> "'${value.replace("'", "''")}'"
            is Value.Boolean -> if (value) "TRUE" else "FALSE"
            Value.Null -> "NULL"
            is Value.Blob -> "x'${value.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }}'"
            is Value.Date -> "DATE '$value'"
            is Value.Time -> "TIME '$value'"
            is Value.Timestamp -> "TIMESTAMP '${value.toString().replace('T', ' ')}'"
        }
}
