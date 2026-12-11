package me.zdziszkee.database.api

import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.ForeignKey
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.catalog.View
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.frontend.syntax.toSql
import me.zdziszkee.database.storage.Value

internal object Dump {
    private const val HEADER = "-- subq dump v1"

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
            catalog.indexes().forEach { [name, indexedTable, columns] ->
                val table = catalog.tableOrNull(indexedTable)?.name ?: indexedTable
                appendLine("CREATE INDEX $name ON $table (${columns.joinToString(", ")});")
            }
            catalog.views().forEach { view -> appendLine(view(view)) }
            tables.forEach { table ->
                if (table.rows.isNotEmpty()) {
                    val rows = table.rows.joinToString(", ") { row -> "(${row.values.joinToString(", ") { it.toSql() }})" }
                    appendLine("INSERT INTO ${table.name} VALUES $rows;")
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
            elements += "CONSTRAINT ${entry.key} PRIMARY KEY (${primaryKey.joinToString(", ")})"
        }
        if (namedPrimaryKey == null && primaryKey.size > 1) {
            elements += "PRIMARY KEY (${primaryKey.joinToString(", ")})"
        }
        elements += namedUnique(table)
        elements += unnamedUnique(table)
        elements += namedCheck(table)
        elements += tableCheck(table)
        return "CREATE TABLE ${table.name} (${elements.joinToString(", ")});"
    }

    private fun column(
        column: Column,
        primaryKey: List<String>,
        namedPrimaryKey: Map.Entry<String, Statement.TableConstraint>?,
        inlineUnique: Set<String>,
    ): String {
        val inlinePrimaryKey =
            namedPrimaryKey == null &&
                primaryKey.size == 1 &&
                primaryKey.single().equals(column.name, ignoreCase = true)
        return buildString {
            append("${column.name} ${column.type}")
            if (column.notNull) append(" NOT NULL")
            if (inlinePrimaryKey) append(" PRIMARY KEY")
            if (column.name.lowercase() in inlineUnique) append(" UNIQUE")
            column.default?.let { append(" DEFAULT ").append(expressionToSql(it)) }
            column.check?.let { append(" CHECK (").append(expressionToSql(it)).append(")") }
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
                "CONSTRAINT $constraintName UNIQUE (${constraint.columns.joinToString(", ")})"
            }
        }

    private fun unnamedUnique(table: Table): List<String> {
        val namedSets = namedUniqueColumnSets(table)
        return uniqueColumnSets(table)
            .filter { set -> set.size > 1 && key(set) !in namedSets }
            .map { set -> "UNIQUE (${set.joinToString(", ")})" }
    }

    private fun namedCheck(table: Table): List<String> =
        table.namedConstraints.entries.mapNotNull { [constraintName, tableConstraint] ->
            (tableConstraint as? Statement.TableConstraint.Check)?.let { constraint ->
                "CONSTRAINT $constraintName CHECK (${expressionToSql(constraint.expression)})"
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
            table.columns.mapNotNull { column ->
                column.references?.copy(columns = listOf(column.name))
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
        val name = foreignKey.name ?: "foreign_key_${table.name}_$index"
        val onDelete = clause("ON DELETE", foreignKey.onDelete.name)
        val onUpdate = clause("ON UPDATE", foreignKey.onUpdate.name)
        return "ALTER TABLE ${table.name} ADD CONSTRAINT $name FOREIGN KEY " +
            "(${foreignKey.columns.joinToString(", ")}) REFERENCES ${foreignKey.referencedTable} " +
            "(${foreignKey.referencedColumns.joinToString(", ")})$onDelete$onUpdate;"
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

    private fun view(view: View): String {
        val columns = view.columns?.let { " (${it.joinToString(", ")})" } ?: ""
        return "CREATE VIEW ${view.name}$columns AS ${view.query.toSql()};"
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
                "(${expressionToSql(expression.left)} ${expression.operator.symbol} ${expressionToSql(expression.right)})"
            }

            is Expression.Not -> {
                "NOT (${expressionToSql(expression.operand)})"
            }

            is Expression.DefaultValue -> {
                "DEFAULT"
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
                "(${expressionToSql(expression.left)} ${expression.operator.symbol} " +
                    "${expression.quantifier.name} (${expression.query.toSql()}))"
            }

            is Expression.Case -> {
                case(expression)
            }

            is Expression.Cast -> {
                "CAST(${expressionToSql(expression.operand)} AS ${expression.target})"
            }

            is Expression.ScalarFunction -> {
                scalarFunction(expression)
            }

            else -> {
                error("Handled by expressionToSql")
            }
        }

    private fun isNull(expression: Expression.IsNull): String {
        val negated = if (expression.negated) "NOT " else ""
        return "(${expressionToSql(expression.operand)} IS ${negated}NULL)"
    }

    private fun between(expression: Expression.Between): String {
        val negated = if (expression.negated) "NOT " else ""
        return "(${expressionToSql(expression.operand)} ${negated}BETWEEN ${expressionToSql(expression.low)} " +
            "AND ${expressionToSql(expression.high)})"
    }

    private fun like(expression: Expression.Like): String {
        val negated = if (expression.negated) "NOT " else ""
        val escape = expression.escape?.let { " ESCAPE ${expressionToSql(it)}" } ?: ""
        return "(${expressionToSql(expression.operand)} ${negated}LIKE ${expressionToSql(expression.pattern)}$escape)"
    }

    private fun columnExpression(expression: Expression.Column): String {
        val qualifier = expression.qualifier
        return if (qualifier == null) expression.name else "$qualifier.${expression.name}"
    }

    private fun function(expression: Expression.Function): String {
        val arguments =
            if (expression.star) {
                "*"
            } else {
                val rendered = expression.arguments.joinToString(", ") { expressionToSql(it) }
                if (expression.distinct) "DISTINCT $rendered" else rendered
            }
        return "${expression.name.uppercase()}($arguments)"
    }

    private fun inSql(expression: Expression.In): String {
        val negated = if (expression.negated) "NOT " else ""
        val operand = expressionToSql(expression.operand)
        val subquery = expression.subquery
        return if (subquery != null) {
            "($operand ${negated}IN (${subquery.toSql()}))"
        } else {
            val elements = expression.elements.joinToString(", ") { expressionToSql(it) }
            "($operand ${negated}IN ($elements))"
        }
    }

    private fun case(expression: Expression.Case): String =
        buildString {
            append("CASE")
            expression.operand?.let {
                append(" ")
                append(expressionToSql(it))
            }
            expression.whens.forEach { [condition, result] ->
                append(" WHEN ")
                append(expressionToSql(condition))
                append(" THEN ")
                append(expressionToSql(result))
            }
            expression.elseResult?.let {
                append(" ELSE ")
                append(expressionToSql(it))
            }
            append(" END")
        }

    private fun scalarFunction(expression: Expression.ScalarFunction): String {
        val arguments = expression.arguments
        return when (val name = expression.name.uppercase()) {
            "SUBSTRING" -> substring(arguments)
            "POSITION" -> position(arguments)
            "TRIM_BOTH", "TRIM_LEADING", "TRIM_TRAILING" -> trim(name, arguments)
            else -> "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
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
            is Value.Text -> "'${value.replace("'", "''")}'"
            is Value.Boolean -> if (value) "TRUE" else "FALSE"
            Value.Null -> "NULL"
            is Value.Date -> "DATE '$value'"
            is Value.Time -> "TIME '$value'"
            is Value.Timestamp -> "TIMESTAMP '${value.toString().replace('T', ' ')}'"
        }
}
