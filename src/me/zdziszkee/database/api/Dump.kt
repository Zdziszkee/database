package me.zdziszkee.database.api

import me.zdziszkee.database.catalog.Catalog
import me.zdziszkee.database.catalog.Column
import me.zdziszkee.database.catalog.FkDef
import me.zdziszkee.database.catalog.Table
import me.zdziszkee.database.catalog.View
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.frontend.ast.toSql
import me.zdziszkee.database.storage.Value

/** Serializes a catalog to a replayable SQL script. */
internal object Dump {
    private const val HEADER = "-- subq dump v1"

    fun render(catalog: Catalog): String =
        buildString {
            appendLine(HEADER)
            val tables = catalog.tables().toList()
            tables.forEach { table -> appendLine(createTableSql(table)) }
            tables.forEach { table ->
                effectiveForeignKeys(table).forEachIndexed { index, foreignKey ->
                    appendLine(foreignKeySql(table, foreignKey, index))
                }
            }
            catalog.indexes().forEach { index ->
                val table = catalog.tableOrNull(index.table)?.name ?: index.table
                appendLine("CREATE INDEX ${index.name} ON $table (${index.columns.joinToString(", ")});")
            }
            catalog.views().forEach { view -> appendLine(viewSql(view)) }
            tables.forEach { table ->
                if (table.rows.isNotEmpty()) {
                    val rows = table.rows.joinToString(", ") { row -> "(${row.values.joinToString(", ") { it.toSql() }})" }
                    appendLine("INSERT INTO ${table.name} VALUES $rows;")
                }
            }
        }

    private fun createTableSql(table: Table): String {
        val elements = mutableListOf<String>()
        val primaryKey = primaryKeyColumns(table)
        val namedPrimaryKey = namedPrimaryKeyEntry(table, primaryKey)
        val inlineUnique = inlineUniqueColumns(table)
        table.columns.forEach { column -> elements += columnSql(column, primaryKey, namedPrimaryKey, inlineUnique) }
        namedPrimaryKey?.let { entry ->
            elements += "CONSTRAINT ${entry.key} PRIMARY KEY (${primaryKey.joinToString(", ")})"
        }
        if (namedPrimaryKey == null && primaryKey.size > 1) {
            elements += "PRIMARY KEY (${primaryKey.joinToString(", ")})"
        }
        elements += namedUniqueSql(table)
        elements += unnamedUniqueSql(table)
        elements += namedCheckSql(table)
        elements += tableCheckSql(table)
        return "CREATE TABLE ${table.name} (${elements.joinToString(", ")});"
    }

    private fun columnSql(
        column: Column,
        primaryKey: List<String>,
        namedPrimaryKey: Map.Entry<String, Statement.TableConstraint>?,
        inlineUnique: Set<String>,
    ): String {
        val sql = StringBuilder("${column.name} ${column.type}")
        if (column.notNull) sql.append(" NOT NULL")
        val inlinePrimaryKey =
            namedPrimaryKey == null &&
                primaryKey.size == 1 &&
                primaryKey.single().equals(column.name, ignoreCase = true)
        if (inlinePrimaryKey) sql.append(" PRIMARY KEY")
        if (column.name.lowercase() in inlineUnique) sql.append(" UNIQUE")
        column.default?.let { sql.append(" DEFAULT ").append(expressionToSql(it)) }
        column.check?.let { sql.append(" CHECK (").append(expressionToSql(it)).append(")") }
        return sql.toString()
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
                equalIgnoreCase(constraint.columns, primaryKey)
        }

    private fun inlineUniqueColumns(table: Table): Set<String> {
        val namedSets = namedUniqueColumnSets(table)
        return uniqueColumnSets(table)
            .filter { set -> set.size == 1 && columnSetKey(set) !in namedSets }
            .map { it.single().lowercase() }
            .toSet()
    }

    private fun namedUniqueColumnSets(table: Table): Set<String> =
        table.namedConstraints.values
            .filterIsInstance<Statement.TableConstraint.Unique>()
            .map { columnSetKey(it.columns) }
            .toSet()

    private fun namedUniqueSql(table: Table): List<String> =
        table.namedConstraints.entries.mapNotNull { entry ->
            (entry.value as? Statement.TableConstraint.Unique)?.let { constraint ->
                "CONSTRAINT ${entry.key} UNIQUE (${constraint.columns.joinToString(", ")})"
            }
        }

    private fun unnamedUniqueSql(table: Table): List<String> {
        val namedSets = namedUniqueColumnSets(table)
        return uniqueColumnSets(table)
            .filter { set -> set.size > 1 && columnSetKey(set) !in namedSets }
            .map { set -> "UNIQUE (${set.joinToString(", ")})" }
    }

    private fun namedCheckSql(table: Table): List<String> =
        table.namedConstraints.entries.mapNotNull { entry ->
            (entry.value as? Statement.TableConstraint.Check)?.let { constraint ->
                "CONSTRAINT ${entry.key} CHECK (${expressionToSql(constraint.expression)})"
            }
        }

    private fun tableCheckSql(table: Table): List<String> {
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
        return sets.distinctBy { columnSetKey(it) }
    }

    private fun columnSetKey(columns: List<String>): String = columns.map { it.lowercase() }.sorted().joinToString(" ")

    private fun equalIgnoreCase(
        left: List<String>,
        right: List<String>,
    ): Boolean = left.size == right.size && left.zip(right).all { (a, b) -> a.equals(b, ignoreCase = true) }

    private fun effectiveForeignKeys(table: Table): List<FkDef> {
        val fromColumns =
            table.columns.mapNotNull { column ->
                column.references?.copy(columns = listOf(column.name))
            }
        return (table.foreignKeys + fromColumns).distinctBy { foreignKey ->
            foreignKey.columns.map { it.lowercase() }.joinToString(",") +
                "|" +
                foreignKey.refTable.lowercase() +
                "|" +
                foreignKey.refColumns.map { it.lowercase() }.joinToString(",") +
                "|" +
                foreignKey.onDelete.name +
                "|" +
                foreignKey.onUpdate.name
        }
    }

    private fun foreignKeySql(
        table: Table,
        foreignKey: FkDef,
        index: Int,
    ): String {
        val name = foreignKey.name ?: "fk_${table.name}_$index"
        val onDelete = refActionClause("ON DELETE", foreignKey.onDelete.name)
        val onUpdate = refActionClause("ON UPDATE", foreignKey.onUpdate.name)
        return "ALTER TABLE ${table.name} ADD CONSTRAINT $name FOREIGN KEY " +
            "(${foreignKey.columns.joinToString(", ")}) REFERENCES ${foreignKey.refTable} " +
            "(${foreignKey.refColumns.joinToString(", ")})$onDelete$onUpdate;"
    }

    private fun refActionClause(
        prefix: String,
        action: String,
    ): String {
        if (action == Statement.RefAction.NO_ACTION.name) return ""
        val sqlAction =
            when (action) {
                Statement.RefAction.SET_NULL.name -> "SET NULL"
                Statement.RefAction.SET_DEFAULT.name -> "SET DEFAULT"
                else -> action
            }
        return " $prefix $sqlAction"
    }

    private fun viewSql(view: View): String {
        val columns = view.columns?.let { " (${it.joinToString(", ")})" } ?: ""
        return "CREATE VIEW ${view.name}$columns AS ${view.query.toSql()};"
    }

    private fun expressionToSql(expression: Expression): String =
        when (expression) {
            is Expression.Literal -> {
                expression.value.toSql()
            }

            is Expression.Column -> {
                columnExpressionSql(expression)
            }

            is Expression.Function -> {
                functionSql(expression)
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
                isNullSql(expression)
            }

            is Expression.In -> {
                inSql(expression)
            }

            is Expression.Between -> {
                betweenSql(expression)
            }

            is Expression.Like -> {
                likeSql(expression)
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
                caseSql(expression)
            }

            is Expression.Cast -> {
                "CAST(${expressionToSql(expression.operand)} AS ${expression.target})"
            }

            is Expression.ScalarFunction -> {
                scalarFunctionSql(expression)
            }

            else -> {
                error("Handled by expressionToSql")
            }
        }

    private fun isNullSql(expression: Expression.IsNull): String {
        val negated = if (expression.negated) "NOT " else ""
        return "(${expressionToSql(expression.operand)} IS ${negated}NULL)"
    }

    private fun betweenSql(expression: Expression.Between): String {
        val negated = if (expression.negated) "NOT " else ""
        return "(${expressionToSql(expression.operand)} ${negated}BETWEEN ${expressionToSql(expression.low)} " +
            "AND ${expressionToSql(expression.high)})"
    }

    private fun likeSql(expression: Expression.Like): String {
        val negated = if (expression.negated) "NOT " else ""
        val escape = expression.escape?.let { " ESCAPE ${expressionToSql(it)}" } ?: ""
        return "(${expressionToSql(expression.operand)} ${negated}LIKE ${expressionToSql(expression.pattern)}$escape)"
    }

    private fun columnExpressionSql(expression: Expression.Column): String {
        val qualifier = expression.qualifier
        return if (qualifier == null) expression.name else "$qualifier.${expression.name}"
    }

    private fun functionSql(expression: Expression.Function): String {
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

    private fun caseSql(expression: Expression.Case): String =
        buildString {
            append("CASE")
            expression.operand?.let {
                append(" ")
                append(expressionToSql(it))
            }
            expression.whens.forEach { whenClause ->
                append(" WHEN ")
                append(expressionToSql(whenClause.condition))
                append(" THEN ")
                append(expressionToSql(whenClause.result))
            }
            expression.elseResult?.let {
                append(" ELSE ")
                append(expressionToSql(it))
            }
            append(" END")
        }

    private fun scalarFunctionSql(expression: Expression.ScalarFunction): String {
        val name = expression.name.uppercase()
        val arguments = expression.arguments
        return when (name) {
            "SUBSTRING" -> substringSql(arguments)
            "POSITION" -> positionSql(arguments)
            "TRIM_BOTH", "TRIM_LEADING", "TRIM_TRAILING" -> trimSql(name, arguments)
            else -> "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
        }
    }

    private fun substringSql(arguments: List<Expression>): String {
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

    private fun positionSql(arguments: List<Expression>): String {
        if (arguments.size != 2) return "POSITION(${arguments.joinToString(", ") { expressionToSql(it) }})"
        return "POSITION(${expressionToSql(arguments[0])} IN ${expressionToSql(arguments[1])})"
    }

    private fun trimSql(
        name: String,
        arguments: List<Expression>,
    ): String {
        if (arguments.size != 2) return "$name(${arguments.joinToString(", ") { expressionToSql(it) }})"
        val mode = name.removePrefix("TRIM_")
        return "TRIM($mode ${expressionToSql(arguments[0])} FROM ${expressionToSql(arguments[1])})"
    }

    private fun Value.toSql(): String =
        when (this) {
            is Value.Int -> value.toString()
            is Value.Decimal -> value.toPlainString()
            is Value.Text -> "'${value.replace("'", "''")}'"
            is Value.Bool -> if (value) "TRUE" else "FALSE"
            Value.Null -> "NULL"
            is Value.Date -> "DATE '$value'"
            is Value.Time -> "TIME '$value'"
            is Value.Timestamp -> "TIMESTAMP '${value.toString().replace('T', ' ')}'"
        }
}
