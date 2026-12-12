package me.zdziszkee.database.frontend

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal

class Parser(
    private val tokens: List<Token>,
    private val allowPlaceholders: Boolean = false,
) {
    private var current = 0

    var parameterCount = 0
        private set

    fun parse(): List<Statement> {
        val statements = mutableListOf<Statement>()
        while (!check(TokenType.END_OF_FILE)) {
            statements += statement()
            if (!match(TokenType.SEMICOLON) && !check(TokenType.END_OF_FILE)) {
                throw error(peek(), "Expected ';' after statement")
            }
        }
        return statements.toList()
    }

    private fun statement(): Statement =
        when {
            match(TokenType.CREATE) -> create()
            match(TokenType.INSERT) -> insert()
            match(TokenType.REPLACE) -> insert(replace = true)
            check(TokenType.SELECT) -> select()
            checkKeyword("WITH") -> select()
            match(TokenType.UPDATE) -> update()
            match(TokenType.DELETE) -> delete()
            match(TokenType.DROP) -> drop()
            match(TokenType.REINDEX) -> reindex()
            match(TokenType.ALTER) -> alter()
            match(TokenType.BEGIN) -> Statement.Begin
            match(TokenType.COMMIT) -> Statement.Commit
            match(TokenType.ROLLBACK) -> rollback()
            matchKeyword("RELEASE") -> releaseSavepoint()
            matchKeyword(SAVEPOINT_KEYWORD) -> savepoint()
            else -> throw error(peek(), "Expected a statement")
        }

    private fun select(): Statement =
        when (val query = parseQuery()) {
            is Statement.Select -> query
            is Statement.Compound -> query
            is Statement.WithQuery -> query
        }

    private fun rollback(): Statement {
        if (!matchKeyword("TO")) return Statement.Rollback
        matchKeyword(SAVEPOINT_KEYWORD)
        val name = consume(TokenType.IDENTIFIER, EXPECTED_SAVEPOINT_NAME).lexeme
        return Statement.RollbackToSavepoint(name)
    }

    private fun releaseSavepoint(): Statement {
        matchKeyword(SAVEPOINT_KEYWORD)
        val name = consume(TokenType.IDENTIFIER, EXPECTED_SAVEPOINT_NAME).lexeme
        return Statement.ReleaseSavepoint(name)
    }

    private fun savepoint(): Statement {
        val name = consume(TokenType.IDENTIFIER, EXPECTED_SAVEPOINT_NAME).lexeme
        return Statement.Savepoint(name)
    }

    private fun ifNotExists(): Boolean {
        if (!matchKeyword("IF")) return false
        consume(TokenType.NOT, "Expected NOT after IF")
        consume(TokenType.EXISTS, "Expected EXISTS after IF NOT")
        return true
    }

    private fun ifExists(): Boolean {
        if (!matchKeyword("IF")) return false
        consume(TokenType.EXISTS, "Expected EXISTS after IF")
        return true
    }

    private fun create(): Statement {
        if (match(TokenType.UNIQUE)) {
            consume(TokenType.INDEX, "Expected INDEX after UNIQUE")
            return createIndex(unique = true)
        }
        if (match(TokenType.INDEX)) return createIndex()
        if (match(TokenType.VIEW)) return createView()
        if (matchKeyword("TRIGGER")) return createTrigger()
        consume(TokenType.TABLE, "Expected TABLE or INDEX after CREATE")
        val ifNotExists = ifNotExists()
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after table name")
        val columns = mutableListOf<Statement.Column>()
        val constraints = mutableListOf<Statement.TableConstraint>()
        do {
            if (isTableConstraintStart()) {
                constraints += tableConstraint()
            } else {
                columns += columnDefinition()
            }
        } while (match(TokenType.COMMA))
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after column definitions")
        return Statement.Create(name, columns.toList(), constraints.toList(), ifNotExists)
    }

    private fun createIndex(unique: Boolean = false): Statement {
        val ifNotExists = ifNotExists()
        val name = consume(TokenType.IDENTIFIER, "Expected index name").lexeme
        consume(TokenType.ON, "Expected ON after index name")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after table name")
        val columns = indexedColumns()
        return Statement.CreateIndex(name, table, columns, ifNotExists, unique)
    }

    private fun createView(): Statement {
        val ifNotExists = ifNotExists()
        val name = consume(TokenType.IDENTIFIER, "Expected view name").lexeme
        val columns =
            if (match(TokenType.LEFT_PARENTHESIS)) {
                identifierList("Expected ')' after view columns")
            } else {
                null
            }
        consume(TokenType.AS, "Expected AS after view name")
        val query = parseQuery()
        return Statement.CreateView(name, query, columns, ifNotExists)
    }

    private fun createTrigger(): Statement {
        val name = consume(TokenType.IDENTIFIER, "Expected trigger name").lexeme
        val timing =
            when {
                matchKeyword("BEFORE") -> {
                    Statement.TriggerTiming.BEFORE
                }

                matchKeyword("AFTER") -> {
                    Statement.TriggerTiming.AFTER
                }

                matchKeyword("INSTEAD") -> {
                    consumeKeyword("OF", "Expected OF after INSTEAD")
                    throw error(peek(), "INSTEAD OF triggers are not supported")
                }

                else -> {
                    Statement.TriggerTiming.BEFORE
                }
            }
        val (event, columns) = triggerEvent()
        consume(TokenType.ON, "Expected ON after trigger event")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        if (matchKeyword("FOR")) {
            consumeKeyword("EACH", "Expected EACH after FOR")
            consumeKeyword("ROW", "Expected ROW after EACH")
        }
        val condition = if (match(TokenType.WHEN)) expression() else null
        if (!match(TokenType.BEGIN)) throw error(peek(), "Expected BEGIN in trigger definition")
        val body = triggerBody()
        return Statement.CreateTrigger(name, timing, event, table, columns, condition, body)
    }

    private fun triggerEvent(): Pair<Statement.TriggerEvent, List<String>?> =
        when {
            match(TokenType.INSERT) -> Statement.TriggerEvent.INSERT to null
            match(TokenType.DELETE) -> Statement.TriggerEvent.DELETE to null
            match(TokenType.UPDATE) -> Statement.TriggerEvent.UPDATE to triggerColumns()
            else -> throw error(peek(), "Expected INSERT, UPDATE or DELETE in trigger definition")
        }

    private fun triggerColumns(): List<String>? {
        if (!matchKeyword("OF")) return null
        val columns = mutableListOf<String>()
        do {
            columns += consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        } while (match(TokenType.COMMA))
        return columns.toList()
    }

    private fun triggerBody(): List<Statement> {
        val body = mutableListOf<Statement>()
        while (true) {
            if (match(TokenType.END)) return body.toList()
            if (check(TokenType.END_OF_FILE)) throw error(peek(), "Expected END in trigger definition")
            body += statement()
            if (!match(TokenType.SEMICOLON) && !check(TokenType.END)) {
                throw error(peek(), "Expected ';' in trigger body")
            }
        }
    }

    private fun drop(): Statement {
        if (match(TokenType.TABLE)) {
            val ifExists = ifExists()
            return Statement.DropTable(consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme, ifExists)
        }
        if (match(TokenType.INDEX)) {
            val ifExists = ifExists()
            return Statement.DropIndex(consume(TokenType.IDENTIFIER, "Expected index name").lexeme, ifExists)
        }
        if (match(TokenType.VIEW)) {
            val ifExists = ifExists()
            return Statement.DropView(consume(TokenType.IDENTIFIER, "Expected view name").lexeme, ifExists)
        }
        if (matchKeyword("TRIGGER")) {
            val ifExists = ifExists()
            return Statement.DropTrigger(consume(TokenType.IDENTIFIER, "Expected trigger name").lexeme, ifExists)
        }
        throw error(peek(), "Expected TABLE, INDEX, VIEW or TRIGGER after DROP")
    }

    private fun reindex(): Statement {
        val name =
            if (check(TokenType.IDENTIFIER)) {
                consume(TokenType.IDENTIFIER, "Expected index or table name").lexeme
            } else {
                null
            }
        return Statement.Reindex(name)
    }

    private fun alter(): Statement {
        consume(TokenType.TABLE, "Expected TABLE after ALTER")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        return Statement.AlterTable(table, alterAction())
    }

    private fun alterAction(): Statement.Action =
        when {
            match(TokenType.ADD) -> {
                val hasColumnKeyword = match(TokenType.COLUMN)
                if (!hasColumnKeyword && isTableConstraintStart()) {
                    Statement.Action.AddConstraint(tableConstraint())
                } else {
                    Statement.Action.AddColumn(columnDefinition())
                }
            }

            match(TokenType.DROP) -> {
                if (match(TokenType.CONSTRAINT)) {
                    val name = consume(TokenType.IDENTIFIER, EXPECTED_CONSTRAINT_NAME).lexeme
                    Statement.Action.DropConstraint(name)
                } else {
                    match(TokenType.COLUMN)
                    val name = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
                    Statement.Action.DropColumn(name)
                }
            }

            match(TokenType.ALTER) -> {
                alterColumnDefault()
            }

            matchKeyword("RENAME") -> {
                renameAction()
            }

            else -> {
                throw error(peek(), "Expected ADD, DROP, ALTER or RENAME after table name")
            }
        }

    private fun renameAction(): Statement.Action {
        if (matchKeyword("TO")) {
            return Statement.Action.RenameTable(consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme)
        }
        match(TokenType.COLUMN)
        val name = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        consumeKeyword("TO", "Expected TO after column name")
        val newName = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        return Statement.Action.RenameColumn(name, newName)
    }

    private fun alterColumnDefault(): Statement.Action {
        match(TokenType.COLUMN)
        val column = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        return when {
            match(TokenType.SET) -> {
                consume(TokenType.DEFAULT, "Expected DEFAULT after SET")
                Statement.Action.SetDefault(column, defaultValue())
            }

            match(TokenType.DROP) -> {
                consume(TokenType.DEFAULT, "Expected DEFAULT after DROP")
                Statement.Action.SetDefault(column, null)
            }

            else -> {
                throw error(peek(), "Expected SET or DROP after column name")
            }
        }
    }

    private fun columnDefinition(): Statement.Column {
        val columnName = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        val type = parseType()
        val constraints = mutableListOf<Statement.ColumnConstraint>()
        while (isColumnConstraintStart()) {
            constraints += columnConstraint()
        }
        return Statement.Column(columnName, type, constraints.toList())
    }

    private fun columnConstraint(): Statement.ColumnConstraint {
        val constraintName =
            if (match(TokenType.CONSTRAINT)) {
                consume(TokenType.IDENTIFIER, EXPECTED_CONSTRAINT_NAME).lexeme
            } else {
                null
            }
        return when {
            match(TokenType.NOT) -> {
                consume(TokenType.NULL, "Expected NULL after NOT")
                Statement.ColumnConstraint.NotNull(constraintName)
            }

            match(TokenType.PRIMARY) -> {
                consumeKeyword(KEYWORD_KEY, "Expected KEY after PRIMARY")
                Statement.ColumnConstraint.PrimaryKey(constraintName)
            }

            match(TokenType.UNIQUE) -> {
                Statement.ColumnConstraint.Unique(constraintName)
            }

            match(TokenType.DEFAULT) -> {
                Statement.ColumnConstraint.DefaultValue(defaultValue())
            }

            match(TokenType.CHECK) -> {
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after CHECK")
                val constraintExpression = expression()
                consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after CHECK constraint")
                Statement.ColumnConstraint.Check(constraintExpression)
            }

            match(TokenType.REFERENCES) -> {
                val [table, columns, onDelete, onUpdate] = target()
                Statement.ColumnConstraint.References(table, columns, onDelete, onUpdate)
            }

            else -> {
                throw error(peek(), "Expected column constraint")
            }
        }
    }

    private fun tableConstraint(): Statement.TableConstraint {
        val constraintName =
            if (match(TokenType.CONSTRAINT)) {
                consume(TokenType.IDENTIFIER, EXPECTED_CONSTRAINT_NAME).lexeme
            } else {
                null
            }
        return when {
            match(TokenType.PRIMARY) -> {
                consumeKeyword(KEYWORD_KEY, "Expected KEY after PRIMARY")
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after PRIMARY KEY")
                val columns = identifierList("Expected ')' after PRIMARY KEY columns")
                Statement.TableConstraint.PrimaryKey(columns, constraintName)
            }

            match(TokenType.UNIQUE) -> {
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after UNIQUE")
                val columns = identifierList("Expected ')' after UNIQUE columns")
                Statement.TableConstraint.Unique(columns, constraintName)
            }

            match(TokenType.CHECK) -> {
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after CHECK")
                val constraintExpression = expression()
                consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after CHECK constraint")
                Statement.TableConstraint.Check(constraintExpression, constraintName)
            }

            match(TokenType.FOREIGN) -> {
                foreignKeyConstraint(constraintName)
            }

            else -> {
                throw error(peek(), "Expected table constraint")
            }
        }
    }

    private fun foreignKeyConstraint(constraintName: String?): Statement.TableConstraint {
        consumeKeyword(KEYWORD_KEY, "Expected KEY after FOREIGN")
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after FOREIGN KEY")
        val columns = identifierList("Expected ')' after FOREIGN KEY columns")
        consume(TokenType.REFERENCES, "Expected REFERENCES after FOREIGN KEY columns")
        val [referencedTable, referencedColumns, onDelete, onUpdate] = target()
        return Statement.TableConstraint.ForeignKey(
            columns,
            referencedTable,
            referencedColumns,
            onDelete,
            onUpdate,
            constraintName,
        )
    }

    private fun target(): Target {
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val columns =
            if (match(TokenType.LEFT_PARENTHESIS)) {
                identifierList("Expected ')' after REFERENCES columns")
            } else {
                emptyList()
            }
        var onDelete: Statement.ReferentialAction? = null
        var onUpdate: Statement.ReferentialAction? = null
        while (match(TokenType.ON)) {
            when {
                match(TokenType.DELETE) -> onDelete = parseReferentialAction()
                match(TokenType.UPDATE) -> onUpdate = parseReferentialAction()
                else -> throw error(peek(), "Expected DELETE or UPDATE after ON")
            }
        }
        return Target(table, columns, onDelete, onUpdate)
    }

    private fun parseReferentialAction(): Statement.ReferentialAction =
        when {
            matchKeyword("CASCADE") -> {
                Statement.ReferentialAction.CASCADE
            }

            matchKeyword("RESTRICT") -> {
                Statement.ReferentialAction.RESTRICT
            }

            match(TokenType.SET) -> {
                when {
                    match(TokenType.NULL) -> Statement.ReferentialAction.SET_NULL
                    match(TokenType.DEFAULT) -> Statement.ReferentialAction.SET_DEFAULT
                    else -> throw error(peek(), "Expected NULL or DEFAULT after SET")
                }
            }

            matchKeyword("NO") -> {
                consumeKeyword("ACTION", "Expected ACTION after NO")
                Statement.ReferentialAction.NO_ACTION
            }

            else -> {
                throw error(peek(), "Expected referential action")
            }
        }

    private fun isColumnConstraintStart(): Boolean = peek().type in COLUMN_CONSTRAINT_STARTERS

    private fun isTableConstraintStart(): Boolean = peek().type in TABLE_CONSTRAINT_STARTERS

    private fun parseType(): Type =
        when {
            match(TokenType.INTEGER) -> Type.INTEGER
            matchKeyword("SIGNED") -> Type.INTEGER
            match(TokenType.REAL) -> Type.REAL
            match(TokenType.TEXT) -> Type.TEXT
            match(TokenType.BOOLEAN) -> Type.BOOLEAN
            match(TokenType.VARCHAR) -> varcharType()
            match(TokenType.CHARACTER) -> characterType()
            match(TokenType.DECIMAL) -> decimalType()
            match(TokenType.NUMERIC) -> decimalType()
            match(TokenType.DATE) -> Type.DATE
            match(TokenType.TIME) -> Type.TIME
            match(TokenType.TIMESTAMP) -> Type.TIMESTAMP
            else -> throw error(peek(), "Expected INT, TEXT or BOOL")
        }

    private fun varcharType(): Type {
        if (!match(TokenType.LEFT_PARENTHESIS)) return Type.VARCHAR()
        val length = integerValue(consume(TokenType.NUMBER, "Expected length after VARCHAR"))
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after VARCHAR length")
        return Type.VARCHAR(length)
    }

    private fun characterType(): Type {
        if (!match(TokenType.LEFT_PARENTHESIS)) return Type.CHARACTER()
        val length = integerValue(consume(TokenType.NUMBER, "Expected length after CHAR"))
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after CHAR length")
        return Type.CHARACTER(length)
    }

    private fun decimalType(): Type {
        if (!match(TokenType.LEFT_PARENTHESIS)) return Type.DECIMAL()
        val precision = integerValue(consume(TokenType.NUMBER, "Expected precision after DECIMAL"))
        val scale =
            if (match(TokenType.COMMA)) {
                integerValue(consume(TokenType.NUMBER, "Expected scale after ','"))
            } else {
                0
            }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after DECIMAL parameters")
        return Type.DECIMAL(precision, scale)
    }

    private fun integerValue(token: Token): Int =
        when (val literal = token.literal) {
            is Long -> {
                try {
                    Math.toIntExact(literal)
                } catch (exception: ArithmeticException) {
                    throw error(token, "Expected integer literal", exception)
                }
            }

            is BigDecimal -> {
                try {
                    literal.intValueExact()
                } catch (exception: ArithmeticException) {
                    throw error(token, "Expected integer literal", exception)
                }
            }

            else -> {
                throw error(token, "Expected integer literal")
            }
        }

    private fun identifierList(closingMessage: String): List<String> {
        val identifiers = mutableListOf<String>()
        do {
            identifiers += consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        } while (match(TokenType.COMMA))
        consume(TokenType.RIGHT_PARENTHESIS, closingMessage)
        return identifiers.toList()
    }

    private fun indexedColumns(): List<String> {
        val columns = mutableListOf<String>()
        do {
            columns += consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            if (!match(TokenType.ASCENDING)) match(TokenType.DESCENDING)
        } while (match(TokenType.COMMA))
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after index columns")
        return columns.toList()
    }

    private fun insert(replace: Boolean = false): Statement {
        val effectiveReplace =
            replace ||
                if (match(TokenType.OR)) {
                    consume(TokenType.REPLACE, "Expected REPLACE after OR")
                    true
                } else {
                    false
                }
        consume(TokenType.INTO, "Expected INTO after INSERT")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val columns =
            if (match(TokenType.LEFT_PARENTHESIS)) {
                identifierList("Expected ')' after column list")
            } else {
                null
            }
        val (rows, query) =
            when {
                match(TokenType.VALUES) -> insertRows() to null
                check(TokenType.SELECT) || checkKeyword("WITH") -> emptyList<List<Expression>>() to parseQuery()
                check(TokenType.LEFT_PARENTHESIS) && isSelectStart(current + 1) -> emptyList<List<Expression>>() to parseQuery()
                else -> throw error(peek(), "Expected VALUES")
            }
        val onConflict = conflict()
        val returning = returning()
        return Statement.Insert(table, columns, rows, query, replace = effectiveReplace, onConflict = onConflict, returning = returning)
    }

    private fun insertRows(): List<List<Expression>> {
        val rows = mutableListOf<List<Expression>>()
        do {
            consume(TokenType.LEFT_PARENTHESIS, "Expected '(' before values")
            val values = mutableListOf<Expression>()
            do {
                values += expression()
            } while (match(TokenType.COMMA))
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after values")
            rows += values
        } while (match(TokenType.COMMA))
        return rows.map { it.toList() }
    }

    private fun conflict(): Statement.Conflict? {
        if (!match(TokenType.ON)) return null
        consumeKeyword("CONFLICT", "Expected CONFLICT after ON")
        val columns =
            if (match(TokenType.LEFT_PARENTHESIS)) {
                identifierList("Expected ')' after conflict target")
            } else {
                emptyList()
            }
        consumeKeyword("DO", "Expected DO after ON CONFLICT")
        if (matchKeyword("NOTHING")) return Statement.Conflict.Nothing(columns)
        val updateToken = peek()
        if (match(TokenType.UPDATE)) {
            if (columns.isEmpty()) throw error(updateToken, "ON CONFLICT DO UPDATE requires a conflict target")
            consume(TokenType.SET, "Expected SET after DO UPDATE")
            val assignments = assignments()
            val where = if (match(TokenType.WHERE)) expression() else null
            return Statement.Conflict.Update(columns, assignments, where)
        }
        throw error(peek(), "Expected NOTHING or UPDATE after DO")
    }

    private fun returning(): List<Statement.Item>? = if (!matchKeyword("RETURNING")) null else projection()

    private fun assignments(): List<Statement.Assignment> {
        val assignments = mutableListOf<Statement.Assignment>()
        do {
            val column = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            consume(TokenType.EQUAL, "Expected '=' after column name")
            assignments += Statement.Assignment(column, expression())
        } while (match(TokenType.COMMA))
        return assignments.toList()
    }

    private fun parseQuery(): Statement.Query {
        if (matchKeyword("WITH")) {
            if (matchKeyword("RECURSIVE")) throw error(peek(), "Recursive CTEs are not supported")
            val ctes = mutableListOf<Statement.Cte>()
            do {
                val name = consume(TokenType.IDENTIFIER, "Expected CTE name").lexeme
                val columns =
                    if (match(TokenType.LEFT_PARENTHESIS)) {
                        identifierList("Expected ')' after CTE columns")
                    } else {
                        null
                    }
                consume(TokenType.AS, "Expected AS in CTE definition")
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' in CTE definition")
                val cteQuery = parseQuery()
                consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after CTE query")
                ctes += Statement.Cte(name, columns, cteQuery)
            } while (match(TokenType.COMMA))
            return Statement.WithQuery(ctes.toList(), parseQuery())
        }
        if (match(TokenType.LEFT_PARENTHESIS)) {
            val query = parseQuery()
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after subquery")
            return query
        }
        consume(TokenType.SELECT, "Expected SELECT")
        val first = selectAfterSelect()
        val operations = mutableListOf<Statement.Operation>()
        while (true) {
            val operator = setOperator() ?: break
            val all =
                when {
                    match(TokenType.ALL) -> true
                    match(TokenType.DISTINCT) -> false
                    else -> false
                }
            consume(TokenType.SELECT, "Expected SELECT after set operation")
            operations += Statement.Operation(operator, all, selectAfterSelect())
        }
        val orderBy = orderBy()
        val limit = if (match(TokenType.LIMIT)) limit() else null
        val offset = if (matchKeyword("OFFSET")) offsetValue() else 0
        return if (operations.isEmpty()) {
            first.copy(orderBy = orderBy, limit = limit, offset = offset)
        } else {
            Statement.Compound(first, operations.toList(), orderBy, limit, offset)
        }
    }

    private fun setOperator(): Statement.SetOperation? =
        when (peek().type) {
            TokenType.UNION -> {
                advance()
                Statement.SetOperation.UNION
            }

            TokenType.INTERSECT -> {
                advance()
                Statement.SetOperation.INTERSECT
            }

            TokenType.EXCEPT -> {
                advance()
                Statement.SetOperation.EXCEPT
            }

            else -> {
                null
            }
        }

    private fun selectAfterSelect(): Statement.Select {
        val distinct =
            when {
                match(TokenType.DISTINCT) -> true
                match(TokenType.ALL) -> false
                else -> false
            }
        val projection = projection()
        val from = if (match(TokenType.FROM)) tableReference() else null
        val joins = if (from != null) joins() else emptyList()
        val where = if (match(TokenType.WHERE)) expression() else null
        val groupBy = groupBy()
        val having = if (match(TokenType.HAVING)) expression() else null
        return Statement.Select(
            projection,
            from,
            joins,
            where,
            groupBy,
            distinct = distinct,
            having = having,
        )
    }

    private fun projection(): List<Statement.Item> {
        val projection = mutableListOf<Statement.Item>()
        do {
            projection +=
                if (match(TokenType.STAR)) {
                    Statement.Item.Star
                } else {
                    val projectionExpression = expression()
                    val alias = optionalAlias()
                    Statement.Item.Expression(projectionExpression, alias)
                }
        } while (match(TokenType.COMMA))
        return projection.toList()
    }

    private fun joins(): List<Statement.Join> {
        val joins = mutableListOf<Statement.Join>()
        while (true) {
            when {
                match(TokenType.NATURAL) -> {
                    joins += naturalJoin()
                }

                match(TokenType.CROSS) -> {
                    consume(TokenType.JOIN, EXPECTED_JOIN)
                    joins += Statement.Join(tableReference(), type = Statement.JoinType.CROSS)
                }

                match(TokenType.COMMA) -> {
                    joins += Statement.Join(tableReference(), type = Statement.JoinType.CROSS, comma = true)
                }

                match(TokenType.LEFT) -> {
                    joins += typedJoin(Statement.JoinType.LEFT)
                }

                match(TokenType.RIGHT) -> {
                    joins += typedJoin(Statement.JoinType.RIGHT)
                }

                match(TokenType.FULL) -> {
                    joins += typedJoin(Statement.JoinType.FULL)
                }

                match(TokenType.INNER) -> {
                    consume(TokenType.JOIN, EXPECTED_JOIN)
                    joins += joinWithCondition(tableReference(), Statement.JoinType.INNER, natural = false)
                }

                match(TokenType.JOIN) -> {
                    joins += joinWithCondition(tableReference(), Statement.JoinType.INNER, natural = false)
                }

                else -> {
                    return joins.toList()
                }
            }
        }
    }

    private fun typedJoin(type: Statement.JoinType): Statement.Join {
        match(TokenType.OUTER)
        consume(TokenType.JOIN, EXPECTED_JOIN)
        return joinWithCondition(tableReference(), type, natural = false)
    }

    private fun naturalJoin(): Statement.Join {
        val type =
            when {
                match(TokenType.LEFT) -> {
                    match(TokenType.OUTER)
                    Statement.JoinType.LEFT
                }

                match(TokenType.RIGHT) -> {
                    match(TokenType.OUTER)
                    Statement.JoinType.RIGHT
                }

                match(TokenType.FULL) -> {
                    match(TokenType.OUTER)
                    Statement.JoinType.FULL
                }

                match(TokenType.CROSS) -> {
                    Statement.JoinType.CROSS
                }

                match(TokenType.INNER) -> {
                    Statement.JoinType.INNER
                }

                else -> {
                    Statement.JoinType.INNER
                }
            }
        consume(TokenType.JOIN, EXPECTED_JOIN)
        return Statement.Join(tableReference(), type = type, natural = true)
    }

    private fun joinWithCondition(
        table: Statement.TableReference,
        type: Statement.JoinType,
        natural: Boolean,
    ): Statement.Join =
        when {
            match(TokenType.ON) -> {
                Statement.Join(table, on = expression(), type = type, natural = natural)
            }

            matchKeyword("USING") -> {
                consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after USING")
                val columns = identifierList("Expected ')' after USING columns")
                Statement.Join(table, type = type, using = columns, natural = natural)
            }

            else -> {
                throw error(peek(), "Expected ON after join target")
            }
        }

    private fun groupBy(): List<Expression> {
        if (!match(TokenType.GROUP)) return emptyList()
        consume(TokenType.BY, "Expected BY after GROUP")
        val expressions = mutableListOf<Expression>()
        do {
            expressions += expression()
        } while (match(TokenType.COMMA))
        return expressions.toList()
    }

    private fun orderBy(): List<Statement.OrderItem> {
        if (!match(TokenType.ORDER)) return emptyList()
        consume(TokenType.BY, "Expected BY after ORDER")
        val items = mutableListOf<Statement.OrderItem>()
        do {
            val orderExpression = expression()
            val descending =
                when {
                    match(TokenType.ASCENDING) -> false
                    match(TokenType.DESCENDING) -> true
                    else -> false
                }
            val nullsFirst =
                if (matchKeyword("NULLS")) {
                    when {
                        matchKeyword("FIRST") -> true
                        matchKeyword("LAST") -> false
                        else -> throw error(peek(), "Expected FIRST or LAST after NULLS")
                    }
                } else {
                    null
                }
            items += Statement.OrderItem(orderExpression, descending, nullsFirst)
        } while (match(TokenType.COMMA))
        return items.toList()
    }

    private fun offsetValue(): Int {
        val token = consume(TokenType.NUMBER, "Expected a number after OFFSET")
        val value = integerValue(token)
        if (value < 0) throw error(token, "OFFSET must not be negative")
        return value
    }

    private fun limit(): Int {
        val token = consume(TokenType.NUMBER, "Expected a number after LIMIT")
        val value = integerValue(token)
        if (value < 0) throw error(token, "LIMIT must not be negative")
        return value
    }

    private fun update(): Statement {
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        consume(TokenType.SET, "Expected SET after table name")
        val assignments = assignments()
        val where = if (match(TokenType.WHERE)) expression() else null
        val returning = returning()
        return Statement.Update(table, assignments, where, alias, returning)
    }

    private fun delete(): Statement {
        consume(TokenType.FROM, "Expected FROM after DELETE")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        val where = if (match(TokenType.WHERE)) expression() else null
        val returning = returning()
        return Statement.Delete(table, where, alias, returning)
    }

    private fun tableReference(): Statement.TableReference {
        if (match(TokenType.LEFT_PARENTHESIS)) {
            if (check(TokenType.IDENTIFIER)) {
                val head = tableReference()
                val innerJoins = joins()
                consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after joined table")
                val alias = optionalAlias()
                return Statement.TableReference(alias = alias, joinedHead = head, joinedJoins = innerJoins)
            }
            val query = parseQuery()
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after subquery")
            val alias = optionalAlias() ?: throw error(peek(), "Derived table requires an alias")
            return Statement.TableReference(alias = alias, subquery = query)
        }
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        return Statement.TableReference(name, alias)
    }

    private fun optionalAlias(): String? =
        when {
            match(TokenType.AS) -> consume(TokenType.IDENTIFIER, "Expected alias").lexeme
            check(TokenType.IDENTIFIER) && (peek().quoted || peek().lexeme.uppercase() !in ALIAS_RESERVED_WORDS) -> advance().lexeme
            else -> null
        }

    private fun expression(): Expression = orExpression()

    private fun orExpression(): Expression {
        var currentExpression = andExpression()
        while (match(TokenType.OR)) {
            currentExpression = Expression.Binary(currentExpression, Expression.Operator.OR, andExpression())
        }
        return currentExpression
    }

    private fun andExpression(): Expression {
        var currentExpression = notExpression()
        while (match(TokenType.AND)) {
            currentExpression = Expression.Binary(currentExpression, Expression.Operator.AND, notExpression())
        }
        return currentExpression
    }

    private fun notExpression(): Expression = if (match(TokenType.NOT)) Expression.Not(notExpression()) else predicateExpression()

    private fun predicateExpression(): Expression {
        val left = additiveExpression()
        if (match(TokenType.IS)) {
            val negated = match(TokenType.NOT)
            consume(TokenType.NULL, "Expected NULL after IS")
            return Expression.IsNull(left, negated)
        }
        val negated = matchNotInfix()
        when {
            match(TokenType.IN) -> return inExpression(left, negated)
            match(TokenType.BETWEEN) -> return betweenExpression(left, negated)
            match(TokenType.LIKE) -> return likeExpression(left, negated)
        }
        val operator = comparisonOperator() ?: return left
        return comparisonExpression(left, operator)
    }

    private fun matchNotInfix(): Boolean {
        if (!check(TokenType.NOT)) return false
        val nextType = tokens.getOrNull(current + 1)?.type
        if (nextType !in NOT_INFIX_FOLLOWERS) return false
        advance()
        return true
    }

    private fun betweenExpression(
        left: Expression,
        negated: Boolean,
    ): Expression {
        val low = additiveExpression()
        consume(TokenType.AND, "Expected AND in BETWEEN")
        val high = additiveExpression()
        return Expression.Between(left, low, high, negated)
    }

    private fun likeExpression(
        left: Expression,
        negated: Boolean,
    ): Expression {
        val pattern = additiveExpression()
        val escape = if (match(TokenType.ESCAPE)) additiveExpression() else null
        return Expression.Like(left, pattern, escape, negated)
    }

    private fun inExpression(
        left: Expression,
        negated: Boolean,
    ): Expression {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after IN")
        if (match(TokenType.RIGHT_PARENTHESIS)) {
            return Expression.In(left, emptyList(), null, negated)
        }
        if (check(TokenType.SELECT) ||
            checkKeyword("WITH") ||
            (check(TokenType.LEFT_PARENTHESIS) && isSelectStart(current + 1))
        ) {
            val query = parseQuery()
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after IN subquery")
            return Expression.In(left, emptyList(), query, negated)
        }
        val elements = mutableListOf<Expression>()
        do {
            elements += expression()
        } while (match(TokenType.COMMA))
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after IN list")
        return Expression.In(left, elements.toList(), null, negated)
    }

    private fun comparisonOperator(): Expression.Operator? =
        when {
            match(TokenType.EQUAL) -> Expression.Operator.EQUAL
            match(TokenType.NOT_EQUAL) -> Expression.Operator.NOT_EQUAL
            match(TokenType.LESS_THAN) -> Expression.Operator.LESS_THAN
            match(TokenType.LESS_THAN_OR_EQUAL) -> Expression.Operator.LESS_THAN_OR_EQUAL
            match(TokenType.GREATER_THAN) -> Expression.Operator.GREATER_THAN
            match(TokenType.GREATER_THAN_OR_EQUAL) -> Expression.Operator.GREATER_THAN_OR_EQUAL
            else -> null
        }

    private fun comparisonExpression(
        left: Expression,
        operator: Expression.Operator,
    ): Expression =
        when {
            match(TokenType.ANY) -> quantifiedExpression(left, operator, Expression.Quantifier.ANY)
            match(TokenType.SOME) -> quantifiedExpression(left, operator, Expression.Quantifier.ANY)
            match(TokenType.ALL) -> quantifiedExpression(left, operator, Expression.Quantifier.ALL)
            else -> Expression.Binary(left, operator, additiveExpression())
        }

    private fun quantifiedExpression(
        left: Expression,
        operator: Expression.Operator,
        quantifier: Expression.Quantifier,
    ): Expression {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after quantifier")
        val query = parseQuery()
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after quantified subquery")
        return Expression.Quantified(left, operator, quantifier, query)
    }

    private fun additiveExpression(): Expression {
        var currentExpression = termExpression()
        while (true) {
            currentExpression =
                when {
                    match(TokenType.PLUS) -> {
                        Expression.Binary(currentExpression, Expression.Operator.PLUS, termExpression())
                    }

                    match(TokenType.MINUS) -> {
                        Expression.Binary(currentExpression, Expression.Operator.MINUS, termExpression())
                    }

                    match(TokenType.CONCATENATE) -> {
                        Expression.Binary(currentExpression, Expression.Operator.CONCATENATE, termExpression())
                    }

                    else -> {
                        return currentExpression
                    }
                }
        }
    }

    private fun termExpression(): Expression {
        var currentExpression = factorExpression()
        while (true) {
            currentExpression =
                when {
                    match(TokenType.STAR) -> {
                        Expression.Binary(currentExpression, Expression.Operator.MULTIPLY, factorExpression())
                    }

                    match(TokenType.SLASH) -> {
                        Expression.Binary(currentExpression, Expression.Operator.DIVIDE, factorExpression())
                    }

                    else -> {
                        return currentExpression
                    }
                }
        }
    }

    private fun factorExpression(): Expression =
        when {
            match(TokenType.PLUS) -> factorExpression()
            match(TokenType.MINUS) -> Expression.Minus(factorExpression())
            else -> primary()
        }

    private fun primary(): Expression =
        when {
            match(TokenType.TIMESTAMP) -> timestampLiteral()
            match(TokenType.DATE) -> dateLiteral()
            match(TokenType.TIME) -> timeLiteral()
            match(TokenType.EXISTS) -> existsExpression()
            match(TokenType.CASE) -> caseExpression()
            match(TokenType.CAST) -> castExpression()
            match(TokenType.DEFAULT) -> Expression.DefaultValue
            match(TokenType.QUESTION) -> placeholder()
            match(TokenType.IDENTIFIER) -> identifier()
            match(TokenType.LEFT_PARENTHESIS) -> parenthesized()
            else -> literal()
        }

    private fun existsExpression(): Expression {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after EXISTS")
        val query = parseQuery()
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after EXISTS subquery")
        return Expression.Exists(query)
    }

    private fun caseExpression(): Expression {
        val operand = if (check(TokenType.WHEN)) null else expression()
        val whens = mutableListOf<Expression.CaseWhen>()
        do {
            consume(TokenType.WHEN, "Expected WHEN in CASE")
            val condition = expression()
            consume(TokenType.THEN, "Expected THEN in CASE")
            val result = expression()
            whens += Expression.CaseWhen(condition, result)
        } while (check(TokenType.WHEN))
        val elseResult = if (match(TokenType.ELSE)) expression() else null
        consume(TokenType.END, "Expected END in CASE")
        return Expression.Case(operand, whens.toList(), elseResult)
    }

    private fun castExpression(): Expression {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after CAST")
        val operand = expression()
        consume(TokenType.AS, "Expected AS in CAST")
        val target = parseType()
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after CAST")
        return Expression.Cast(operand, target)
    }

    private fun placeholder(): Expression {
        if (!allowPlaceholders) throw error(previous(), "Placeholders are only allowed in prepared statements")
        return Expression.Placeholder(parameterCount++)
    }

    private fun identifier(): Expression {
        val name = previous().lexeme
        return when {
            match(TokenType.DOT) -> Expression.Column(consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme, name)
            match(TokenType.LEFT_PARENTHESIS) -> functionCall(name)
            else -> Expression.Column(name)
        }
    }

    private fun parenthesized(): Expression {
        val isSubqueryStart = check(TokenType.LEFT_PARENTHESIS) && isSelectStart(current + 1)
        if (check(TokenType.SELECT) || checkKeyword("WITH") || isSubqueryStart) {
            val query = parseQuery()
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after scalar subquery")
            return Expression.Subquery(query)
        }
        val parenthesizedExpression = expression()
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after expression")
        return parenthesizedExpression
    }

    private fun functionCall(name: String): Expression =
        when (val upperName = name.uppercase()) {
            "SUBSTRING" -> {
                substringFunction()
            }

            "TRIM" -> {
                trimFunction()
            }

            "POSITION" -> {
                positionFunction()
            }

            else -> {
                if (upperName in SCALAR_FUNCTIONS) {
                    scalarFunctionCall(upperName)
                } else {
                    aggregateFunctionCall(name)
                }
            }
        }

    private fun scalarFunctionCall(name: String): Expression {
        val arguments = mutableListOf<Expression>()
        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            do {
                arguments += expression()
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after function arguments")
        return Expression.ScalarFunction(name, arguments.toList())
    }

    private fun substringFunction(): Expression {
        val text = expression()
        consume(TokenType.FROM, "Expected FROM in SUBSTRING")
        val start = expression()
        val arguments = mutableListOf(text, start)
        if (matchKeyword("FOR")) {
            arguments += expression()
        }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after SUBSTRING arguments")
        return Expression.ScalarFunction("SUBSTRING", arguments.toList())
    }

    private fun positionFunction(): Expression {
        val substring = additiveExpression()
        consume(TokenType.IN, "Expected IN in POSITION")
        val text = expression()
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after POSITION arguments")
        return Expression.ScalarFunction("POSITION", listOf(substring, text))
    }

    private fun trimFunction(): Expression {
        val name =
            when {
                matchKeyword("BOTH") -> "TRIM_BOTH"
                matchKeyword("LEADING") -> "TRIM_LEADING"
                matchKeyword("TRAILING") -> "TRIM_TRAILING"
                else -> "TRIM_BOTH"
            }
        val characters = Expression.Literal(Value.Text(" "))
        val arguments =
            if (match(TokenType.FROM)) {
                val text = expression()
                listOf(characters, text)
            } else {
                val first = expression()
                if (match(TokenType.FROM)) {
                    val text = expression()
                    listOf(first, text)
                } else {
                    listOf(characters, first)
                }
            }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after TRIM arguments")
        return Expression.ScalarFunction(name, arguments)
    }

    private fun aggregateFunctionCall(name: String): Expression.Function {
        if (match(TokenType.STAR)) {
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after '*'")
            return Expression.Function(name, emptyList(), star = true)
        }
        val distinct =
            when {
                match(TokenType.DISTINCT) -> true
                match(TokenType.ALL) -> false
                else -> false
            }
        val arguments = mutableListOf<Expression>()
        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            do {
                arguments += expression()
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after function arguments")
        return Expression.Function(name, arguments.toList(), distinct = distinct)
    }

    private fun literal(): Expression =
        when {
            match(TokenType.TRUE) -> {
                Expression.Literal(Value.Boolean(true))
            }

            match(TokenType.FALSE) -> {
                Expression.Literal(Value.Boolean(false))
            }

            match(TokenType.NULL) -> {
                Expression.Literal(Value.Null)
            }

            match(TokenType.NUMBER) -> {
                numberLiteralExpression(previous(), negative = false)
            }

            match(TokenType.STRING) -> {
                stringLiteralExpression(previous())
            }

            else -> {
                throw error(peek(), "Expected expression")
            }
        }

    private fun numberLiteralExpression(
        token: Token,
        negative: Boolean,
    ): Expression =
        when (val literal = token.literal) {
            is Long -> Expression.Literal(Value.Integer(if (negative) -literal else literal))
            is BigDecimal -> Expression.Literal(Value.Decimal(if (negative) literal.negate() else literal))
            else -> throw error(token, "Expected number literal")
        }

    private fun stringLiteralExpression(token: Token): Expression {
        val literal = token.literal
        return Expression.Literal(if (literal is ByteArray) Value.Blob(literal) else Value.Text(stringLiteralValue(token)))
    }

    private fun stringLiteralValue(token: Token): String = token.literal as? String ?: throw error(token, "Expected string literal")

    private fun dateLiteral(): Expression {
        val token = consume(TokenType.STRING, "Expected string literal after DATE")
        val text = stringLiteralValue(token)
        val parsed =
            try {
                LocalDate.parse(text)
            } catch (exception: IllegalArgumentException) {
                throw error(token, "Invalid DATE literal", exception)
            }
        return Expression.Literal(Value.Date(parsed))
    }

    private fun timeLiteral(): Expression {
        val token = consume(TokenType.STRING, "Expected string literal after TIME")
        val text = stringLiteralValue(token)
        val parsed =
            try {
                LocalTime.parse(text)
            } catch (exception: IllegalArgumentException) {
                throw error(token, "Invalid TIME literal", exception)
            }
        return Expression.Literal(Value.Time(parsed))
    }

    private fun timestampLiteral(): Expression {
        val token = consume(TokenType.STRING, "Expected string literal after TIMESTAMP")
        val text = stringLiteralValue(token)
        val normalized = if (text.contains(' ') && !text.contains('T')) text.replaceFirst(' ', 'T') else text
        val parsed =
            try {
                LocalDateTime.parse(normalized)
            } catch (exception: IllegalArgumentException) {
                throw error(token, "Invalid TIMESTAMP literal", exception)
            }
        return Expression.Literal(Value.Timestamp(parsed))
    }

    private fun defaultValue(): Expression =
        when {
            match(TokenType.MINUS) -> {
                val token = consume(TokenType.NUMBER, "Expected number after '-'")
                numberLiteralExpression(token, negative = true)
            }

            match(TokenType.PLUS) -> {
                val token = consume(TokenType.NUMBER, "Expected number after '+'")
                numberLiteralExpression(token, negative = false)
            }

            match(TokenType.DATE) -> {
                dateLiteral()
            }

            match(TokenType.TIME) -> {
                timeLiteral()
            }

            match(TokenType.TIMESTAMP) -> {
                timestampLiteral()
            }

            match(TokenType.TRUE) -> {
                Expression.Literal(Value.Boolean(true))
            }

            match(TokenType.FALSE) -> {
                Expression.Literal(Value.Boolean(false))
            }

            match(TokenType.NULL) -> {
                Expression.Literal(Value.Null)
            }

            match(TokenType.STRING) -> {
                stringLiteralExpression(previous())
            }

            match(TokenType.NUMBER) -> {
                numberLiteralExpression(previous(), negative = false)
            }

            else -> {
                throw error(peek(), "Expected default value")
            }
        }

    private fun match(type: TokenType): Boolean {
        if (!check(type)) return false
        advance()
        return true
    }

    private fun check(type: TokenType): Boolean = peek().type == type

    private fun advance(): Token {
        if (!check(TokenType.END_OF_FILE)) current++
        return previous()
    }

    private fun peek(): Token = tokens[current]

    private fun previous(): Token = tokens[current - 1]

    private fun consume(
        type: TokenType,
        message: String,
    ): Token {
        if (check(type)) return advance()
        throw error(peek(), message)
    }

    private fun checkKeyword(word: String): Boolean =
        peek().type == TokenType.IDENTIFIER && !peek().quoted && peek().lexeme.equals(word, ignoreCase = true)

    private fun matchKeyword(word: String): Boolean {
        if (!checkKeyword(word)) return false
        advance()
        return true
    }

    private fun consumeKeyword(
        word: String,
        message: String,
    ) {
        if (matchKeyword(word)) return
        throw error(peek(), message)
    }

    private fun isSelectStart(index: Int): Boolean = tokens.getOrNull(index)?.type == TokenType.SELECT

    private fun error(
        token: Token,
        message: String,
        cause: Throwable? = null,
    ): Failure {
        val [_, lexeme, position] = token
        return Failure("$message, found '$lexeme'", position, cause)
    }

    private data class Target(
        val table: String,
        val columns: List<String>,
        val onDelete: Statement.ReferentialAction?,
        val onUpdate: Statement.ReferentialAction?,
    )

    private companion object {
        const val EXPECTED_COLUMN_NAME = "Expected column name"
        const val EXPECTED_TABLE_NAME = "Expected table name"
        const val EXPECTED_JOIN = "Expected JOIN"
        const val EXPECTED_SAVEPOINT_NAME = "Expected savepoint name"
        const val EXPECTED_CONSTRAINT_NAME = "Expected constraint name"
        const val SAVEPOINT_KEYWORD = "SAVEPOINT"
        const val KEYWORD_KEY = "KEY"
        val ALIAS_RESERVED_WORDS =
            setOf("LEFT", "RIGHT", "FULL", "NATURAL", "OUTER", "CROSS", "INNER", "JOIN", "USING", "RETURNING")
        val COLUMN_CONSTRAINT_STARTERS =
            setOf(
                TokenType.CONSTRAINT,
                TokenType.NOT,
                TokenType.PRIMARY,
                TokenType.UNIQUE,
                TokenType.DEFAULT,
                TokenType.CHECK,
                TokenType.REFERENCES,
            )
        val TABLE_CONSTRAINT_STARTERS =
            setOf(
                TokenType.CONSTRAINT,
                TokenType.PRIMARY,
                TokenType.UNIQUE,
                TokenType.CHECK,
                TokenType.FOREIGN,
            )
        val NOT_INFIX_FOLLOWERS = setOf(TokenType.IN, TokenType.BETWEEN, TokenType.LIKE)
        val SCALAR_FUNCTIONS = setOf("UPPER", "LOWER", "LENGTH", "CHAR_LENGTH", "ABS", "COALESCE", "NULLIF")
    }
}
