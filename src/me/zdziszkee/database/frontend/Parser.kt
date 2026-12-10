package me.zdziszkee.database.frontend

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal

class Parser(
    private val tokens: List<Token>,
) {
    private var current = 0

    fun parse(): List<Statement> {
        val statements = mutableListOf<Statement>()
        while (!check(TokenType.EOF)) {
            statements += statement()
            if (!match(TokenType.SEMICOLON) && !check(TokenType.EOF)) {
                throw error(peek(), "Expected ';' after statement")
            }
        }
        return statements.toList()
    }

    private fun statement(): Statement =
        when {
            match(TokenType.CREATE) -> create()
            match(TokenType.INSERT) -> insert()
            check(TokenType.SELECT) -> select()
            match(TokenType.UPDATE) -> update()
            match(TokenType.DELETE) -> delete()
            match(TokenType.DROP) -> drop()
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

    private fun create(): Statement {
        if (match(TokenType.INDEX)) return createIndex()
        if (match(TokenType.VIEW)) return createView()
        consume(TokenType.TABLE, "Expected TABLE or INDEX after CREATE")
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = mutableListOf<Statement.Column>()
        val constraints = mutableListOf<Statement.TableConstraint>()
        do {
            if (isTableConstraintStart()) {
                constraints += tableConstraint()
            } else {
                columns += columnDef()
            }
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after column definitions")
        return Statement.Create(name, columns.toList(), constraints.toList())
    }

    private fun createIndex(): Statement {
        val name = consume(TokenType.IDENTIFIER, "Expected index name").lexeme
        consume(TokenType.ON, "Expected ON after index name")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = identifierList("Expected ')' after index columns")
        return Statement.CreateIndex(name, table, columns)
    }

    private fun createView(): Statement {
        val name = consume(TokenType.IDENTIFIER, "Expected view name").lexeme
        val columns =
            if (match(TokenType.LPAREN)) {
                identifierList("Expected ')' after view columns")
            } else {
                null
            }
        consume(TokenType.AS, "Expected AS after view name")
        val query = parseQuery()
        return Statement.CreateView(name, query, columns)
    }

    private fun drop(): Statement =
        when {
            match(TokenType.TABLE) -> Statement.DropTable(consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme)
            match(TokenType.INDEX) -> Statement.DropIndex(consume(TokenType.IDENTIFIER, "Expected index name").lexeme)
            match(TokenType.VIEW) -> Statement.DropView(consume(TokenType.IDENTIFIER, "Expected view name").lexeme)
            else -> throw error(peek(), "Expected TABLE or INDEX after DROP")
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
                    Statement.Action.AddColumn(columnDef())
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

            else -> {
                throw error(peek(), "Expected ADD, DROP or ALTER after table name")
            }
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

    private fun columnDef(): Statement.Column {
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
                Statement.ColumnConstraint.DefaultVal(defaultValue())
            }

            match(TokenType.CHECK) -> {
                consume(TokenType.LPAREN, "Expected '(' after CHECK")
                val constraintExpression = expression()
                consume(TokenType.RPAREN, "Expected ')' after CHECK constraint")
                Statement.ColumnConstraint.Check(constraintExpression)
            }

            match(TokenType.REFERENCES) -> {
                val target = target()
                Statement.ColumnConstraint.References(target.table, target.columns, target.onDelete, target.onUpdate)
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
                consume(TokenType.LPAREN, "Expected '(' after PRIMARY KEY")
                val columns = identifierList("Expected ')' after PRIMARY KEY columns")
                Statement.TableConstraint.PrimaryKey(columns, constraintName)
            }

            match(TokenType.UNIQUE) -> {
                consume(TokenType.LPAREN, "Expected '(' after UNIQUE")
                val columns = identifierList("Expected ')' after UNIQUE columns")
                Statement.TableConstraint.Unique(columns, constraintName)
            }

            match(TokenType.CHECK) -> {
                consume(TokenType.LPAREN, "Expected '(' after CHECK")
                val constraintExpression = expression()
                consume(TokenType.RPAREN, "Expected ')' after CHECK constraint")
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
        consume(TokenType.LPAREN, "Expected '(' after FOREIGN KEY")
        val columns = identifierList("Expected ')' after FOREIGN KEY columns")
        consume(TokenType.REFERENCES, "Expected REFERENCES after FOREIGN KEY columns")
        val target = target()
        return Statement.TableConstraint.ForeignKey(
            columns,
            target.table,
            target.columns,
            target.onDelete,
            target.onUpdate,
            constraintName,
        )
    }

    private fun target(): Target {
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val columns =
            if (match(TokenType.LPAREN)) {
                identifierList("Expected ')' after REFERENCES columns")
            } else {
                emptyList()
            }
        var onDelete: Statement.RefAction? = null
        var onUpdate: Statement.RefAction? = null
        while (match(TokenType.ON)) {
            when {
                match(TokenType.DELETE) -> onDelete = parseRefAction()
                match(TokenType.UPDATE) -> onUpdate = parseRefAction()
                else -> throw error(peek(), "Expected DELETE or UPDATE after ON")
            }
        }
        return Target(table, columns, onDelete, onUpdate)
    }

    private fun parseRefAction(): Statement.RefAction =
        when {
            matchKeyword("CASCADE") -> {
                Statement.RefAction.CASCADE
            }

            matchKeyword("RESTRICT") -> {
                Statement.RefAction.RESTRICT
            }

            match(TokenType.SET) -> {
                when {
                    match(TokenType.NULL) -> Statement.RefAction.SET_NULL
                    match(TokenType.DEFAULT) -> Statement.RefAction.SET_DEFAULT
                    else -> throw error(peek(), "Expected NULL or DEFAULT after SET")
                }
            }

            matchKeyword("NO") -> {
                consumeKeyword("ACTION", "Expected ACTION after NO")
                Statement.RefAction.NO_ACTION
            }

            else -> {
                throw error(peek(), "Expected referential action")
            }
        }

    private fun isColumnConstraintStart(): Boolean = peek().type in COLUMN_CONSTRAINT_STARTERS

    private fun isTableConstraintStart(): Boolean = peek().type in TABLE_CONSTRAINT_STARTERS

    private fun parseType(): Type =
        when {
            match(TokenType.INT) -> Type.INT
            match(TokenType.TEXT) -> Type.TEXT
            match(TokenType.BOOL) -> Type.BOOL
            match(TokenType.VARCHAR) -> varcharType()
            match(TokenType.CHAR) -> charType()
            match(TokenType.DECIMAL) -> decimalType()
            match(TokenType.NUMERIC) -> decimalType()
            match(TokenType.DATE) -> Type.DATE
            match(TokenType.TIME) -> Type.TIME
            match(TokenType.TIMESTAMP) -> Type.TIMESTAMP
            else -> throw error(peek(), "Expected INT, TEXT or BOOL")
        }

    private fun varcharType(): Type {
        if (!match(TokenType.LPAREN)) return Type.VARCHAR()
        val length = integerValue(consume(TokenType.NUMBER, "Expected length after VARCHAR"))
        consume(TokenType.RPAREN, "Expected ')' after VARCHAR length")
        return Type.VARCHAR(length)
    }

    private fun charType(): Type {
        if (!match(TokenType.LPAREN)) return Type.CHAR()
        val length = integerValue(consume(TokenType.NUMBER, "Expected length after CHAR"))
        consume(TokenType.RPAREN, "Expected ')' after CHAR length")
        return Type.CHAR(length)
    }

    private fun decimalType(): Type {
        if (!match(TokenType.LPAREN)) return Type.DECIMAL()
        val precision = integerValue(consume(TokenType.NUMBER, "Expected precision after DECIMAL"))
        val scale =
            if (match(TokenType.COMMA)) {
                integerValue(consume(TokenType.NUMBER, "Expected scale after ','"))
            } else {
                0
            }
        consume(TokenType.RPAREN, "Expected ')' after DECIMAL parameters")
        return Type.DECIMAL(precision, scale)
    }

    private fun integerValue(token: Token): Int =
        when (val literal = token.literal) {
            is Int -> {
                literal
            }

            is BigDecimal -> {
                try {
                    literal.intValueExact()
                } catch (e: ArithmeticException) {
                    throw error(token, "Expected integer literal", e)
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
        consume(TokenType.RPAREN, closingMessage)
        return identifiers.toList()
    }

    private fun insert(): Statement {
        consume(TokenType.INTO, "Expected INTO after INSERT")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val columns =
            if (match(TokenType.LPAREN)) {
                identifierList("Expected ')' after column list")
            } else {
                null
            }
        return when {
            match(TokenType.VALUES) -> {
                insertValues(table, columns)
            }

            check(TokenType.SELECT) -> {
                Statement.Insert(table, columns, query = parseQuery())
            }

            check(TokenType.LPAREN) && isSelectStart(current + 1) -> {
                Statement.Insert(table, columns, query = parseQuery())
            }

            else -> {
                throw error(peek(), "Expected VALUES")
            }
        }
    }

    private fun insertValues(
        table: String,
        columns: List<String>?,
    ): Statement {
        val rows = mutableListOf<List<Expression>>()
        do {
            consume(TokenType.LPAREN, "Expected '(' before values")
            val values = mutableListOf<Expression>()
            do {
                values += expression()
            } while (match(TokenType.COMMA))
            consume(TokenType.RPAREN, "Expected ')' after values")
            rows += values
        } while (match(TokenType.COMMA))
        return Statement.Insert(table, columns, rows.map { it.toList() })
    }

    private fun parseQuery(): Statement.Query {
        if (match(TokenType.LPAREN)) {
            val query = parseQuery()
            consume(TokenType.RPAREN, "Expected ')' after subquery")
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
        return if (operations.isEmpty()) {
            first.copy(orderBy = orderBy, limit = limit)
        } else {
            Statement.Compound(first, operations.toList(), orderBy, limit)
        }
    }

    private fun setOperator(): Statement.SetOp? =
        when (peek().type) {
            TokenType.UNION -> {
                advance()
                Statement.SetOp.UNION
            }

            TokenType.INTERSECT -> {
                advance()
                Statement.SetOp.INTERSECT
            }

            TokenType.EXCEPT -> {
                advance()
                Statement.SetOp.EXCEPT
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
        consume(TokenType.FROM, "Expected FROM")
        val from = tableRef()
        val joins = joins()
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
                    val alias = if (match(TokenType.AS)) consume(TokenType.IDENTIFIER, "Expected alias").lexeme else null
                    Statement.Item.Expr(projectionExpression, alias)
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
                    joins += Statement.Join(tableRef(), type = Statement.JoinType.CROSS)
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
                    joins += joinWithCondition(tableRef(), Statement.JoinType.INNER, natural = false)
                }

                match(TokenType.JOIN) -> {
                    joins += joinWithCondition(tableRef(), Statement.JoinType.INNER, natural = false)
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
        return joinWithCondition(tableRef(), type, natural = false)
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
        return Statement.Join(tableRef(), type = type, natural = true)
    }

    private fun joinWithCondition(
        table: Statement.TableRef,
        type: Statement.JoinType,
        natural: Boolean,
    ): Statement.Join =
        when {
            match(TokenType.ON) -> {
                Statement.Join(table, on = expression(), type = type, natural = natural)
            }

            matchKeyword("USING") -> {
                consume(TokenType.LPAREN, "Expected '(' after USING")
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
                    match(TokenType.ASC) -> false
                    match(TokenType.DESC) -> true
                    else -> false
                }
            items += Statement.OrderItem(orderExpression, descending)
        } while (match(TokenType.COMMA))
        return items.toList()
    }

    private fun limit(): Int {
        val token = consume(TokenType.NUMBER, "Expected a number after LIMIT")
        val value = token.literal as? Int ?: throw error(token, "Expected a number after LIMIT")
        if (value < 0) throw error(token, "LIMIT must not be negative")
        return value
    }

    private fun update(): Statement {
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        consume(TokenType.SET, "Expected SET after table name")
        val assignments = mutableListOf<Statement.Assignment>()
        do {
            val column = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            consume(TokenType.EQ, "Expected '=' after column name")
            assignments += Statement.Assignment(column, expression())
        } while (match(TokenType.COMMA))
        val where = if (match(TokenType.WHERE)) expression() else null
        return Statement.Update(table, assignments.toList(), where, alias)
    }

    private fun delete(): Statement {
        consume(TokenType.FROM, "Expected FROM after DELETE")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        val where = if (match(TokenType.WHERE)) expression() else null
        return Statement.Delete(table, where, alias)
    }

    private fun tableRef(): Statement.TableRef {
        if (match(TokenType.LPAREN)) {
            val query = parseQuery()
            consume(TokenType.RPAREN, "Expected ')' after subquery")
            val alias = optionalAlias()
            if (alias == null) throw error(peek(), "Derived table requires an alias")
            return Statement.TableRef(alias = alias, subquery = query)
        }
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias = optionalAlias()
        return Statement.TableRef(name, alias)
    }

    private fun optionalAlias(): String? =
        when {
            match(TokenType.AS) -> consume(TokenType.IDENTIFIER, "Expected alias").lexeme
            check(TokenType.IDENTIFIER) && peek().lexeme.uppercase() !in ALIAS_RESERVED_WORDS -> advance().lexeme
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
        consume(TokenType.LPAREN, "Expected '(' after IN")
        if (check(TokenType.SELECT) || check(TokenType.LPAREN)) {
            val query = parseQuery()
            consume(TokenType.RPAREN, "Expected ')' after IN subquery")
            return Expression.In(left, emptyList(), query, negated)
        }
        val elements = mutableListOf<Expression>()
        do {
            elements += expression()
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after IN list")
        return Expression.In(left, elements.toList(), null, negated)
    }

    private fun comparisonOperator(): Expression.Operator? =
        when {
            match(TokenType.EQ) -> Expression.Operator.EQ
            match(TokenType.NEQ) -> Expression.Operator.NEQ
            match(TokenType.LT) -> Expression.Operator.LT
            match(TokenType.LTE) -> Expression.Operator.LTE
            match(TokenType.GT) -> Expression.Operator.GT
            match(TokenType.GTE) -> Expression.Operator.GTE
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
        consume(TokenType.LPAREN, "Expected '(' after quantifier")
        val query = parseQuery()
        consume(TokenType.RPAREN, "Expected ')' after quantified subquery")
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

                    match(TokenType.CONCAT) -> {
                        Expression.Binary(currentExpression, Expression.Operator.CONCAT, termExpression())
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
            match(TokenType.IDENTIFIER) -> identifier()
            match(TokenType.LPAREN) -> parenthesized()
            else -> literal()
        }

    private fun existsExpression(): Expression {
        consume(TokenType.LPAREN, "Expected '(' after EXISTS")
        val query = parseQuery()
        consume(TokenType.RPAREN, "Expected ')' after EXISTS subquery")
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
        consume(TokenType.LPAREN, "Expected '(' after CAST")
        val operand = expression()
        consume(TokenType.AS, "Expected AS in CAST")
        val target = parseType()
        consume(TokenType.RPAREN, "Expected ')' after CAST")
        return Expression.Cast(operand, target)
    }

    private fun identifier(): Expression {
        val name = previous().lexeme
        return when {
            match(TokenType.DOT) -> Expression.Column(consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme, name)
            match(TokenType.LPAREN) -> functionCall(name)
            else -> Expression.Column(name)
        }
    }

    private fun parenthesized(): Expression {
        val isSubqueryStart = check(TokenType.LPAREN) && isSelectStart(current + 1)
        if (check(TokenType.SELECT) || isSubqueryStart) {
            val query = parseQuery()
            consume(TokenType.RPAREN, "Expected ')' after scalar subquery")
            return Expression.Subquery(query)
        }
        val parenthesizedExpression = expression()
        consume(TokenType.RPAREN, "Expected ')' after expression")
        return parenthesizedExpression
    }

    private fun functionCall(name: String): Expression {
        val upperName = name.uppercase()
        return when (upperName) {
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
    }

    private fun scalarFunctionCall(name: String): Expression {
        val arguments = mutableListOf<Expression>()
        if (!check(TokenType.RPAREN)) {
            do {
                arguments += expression()
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RPAREN, "Expected ')' after function arguments")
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
        consume(TokenType.RPAREN, "Expected ')' after SUBSTRING arguments")
        return Expression.ScalarFunction("SUBSTRING", arguments.toList())
    }

    private fun positionFunction(): Expression {
        val substring = additiveExpression()
        consume(TokenType.IN, "Expected IN in POSITION")
        val text = expression()
        consume(TokenType.RPAREN, "Expected ')' after POSITION arguments")
        return Expression.ScalarFunction("POSITION", listOf(substring, text))
    }

    private fun trimFunction(): Expression {
        val functionName =
            when {
                matchKeyword("BOTH") -> "TRIM_BOTH"
                matchKeyword("LEADING") -> "TRIM_LEADING"
                matchKeyword("TRAILING") -> "TRIM_TRAILING"
                else -> "TRIM_BOTH"
            }
        val defaultChars = Expression.Literal(Value.Text(" "))
        val arguments =
            if (match(TokenType.FROM)) {
                val text = expression()
                listOf(defaultChars, text)
            } else {
                val first = expression()
                if (match(TokenType.FROM)) {
                    val text = expression()
                    listOf(first, text)
                } else {
                    listOf(defaultChars, first)
                }
            }
        consume(TokenType.RPAREN, "Expected ')' after TRIM arguments")
        return Expression.ScalarFunction(functionName, arguments)
    }

    private fun aggregateFunctionCall(name: String): Expression.Function {
        if (match(TokenType.STAR)) {
            consume(TokenType.RPAREN, "Expected ')' after '*'")
            return Expression.Function(name, emptyList(), star = true)
        }
        val distinct =
            when {
                match(TokenType.DISTINCT) -> true
                match(TokenType.ALL) -> false
                else -> false
            }
        val arguments = mutableListOf<Expression>()
        if (!check(TokenType.RPAREN)) {
            do {
                arguments += expression()
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RPAREN, "Expected ')' after function arguments")
        return Expression.Function(name, arguments.toList(), distinct = distinct)
    }

    private fun literal(): Expression =
        when {
            match(TokenType.TRUE) -> {
                Expression.Literal(Value.Bool(true))
            }

            match(TokenType.FALSE) -> {
                Expression.Literal(Value.Bool(false))
            }

            match(TokenType.NULL) -> {
                Expression.Literal(Value.Null)
            }

            match(TokenType.NUMBER) -> {
                numberLiteralExpression(previous(), negative = false)
            }

            match(TokenType.STRING) -> {
                Expression.Literal(Value.Text(stringLiteralValue(previous())))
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
            is Int -> Expression.Literal(Value.Int(if (negative) -literal else literal))
            is BigDecimal -> Expression.Literal(Value.Decimal(if (negative) literal.negate() else literal))
            else -> throw error(token, "Expected number literal")
        }

    private fun stringLiteralValue(token: Token): String = token.literal as? String ?: throw error(token, "Expected string literal")

    private fun dateLiteral(): Expression {
        val token = consume(TokenType.STRING, "Expected string literal after DATE")
        val text = stringLiteralValue(token)
        val parsed =
            try {
                LocalDate.parse(text)
            } catch (e: IllegalArgumentException) {
                throw error(token, "Invalid DATE literal", e)
            }
        return Expression.Literal(Value.Date(parsed))
    }

    private fun timeLiteral(): Expression {
        val token = consume(TokenType.STRING, "Expected string literal after TIME")
        val text = stringLiteralValue(token)
        val parsed =
            try {
                LocalTime.parse(text)
            } catch (e: IllegalArgumentException) {
                throw error(token, "Invalid TIME literal", e)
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
            } catch (e: IllegalArgumentException) {
                throw error(token, "Invalid TIMESTAMP literal", e)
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
                Expression.Literal(Value.Bool(true))
            }

            match(TokenType.FALSE) -> {
                Expression.Literal(Value.Bool(false))
            }

            match(TokenType.NULL) -> {
                Expression.Literal(Value.Null)
            }

            match(TokenType.STRING) -> {
                Expression.Literal(Value.Text(stringLiteralValue(previous())))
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
        if (!check(TokenType.EOF)) current++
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

    private fun checkKeyword(word: String): Boolean = peek().lexeme.equals(word, ignoreCase = true)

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
    ): Failure = Failure("$message, found '${token.lexeme}'", token.position, cause)

    private data class Target(
        val table: String,
        val columns: List<String>,
        val onDelete: Statement.RefAction?,
        val onUpdate: Statement.RefAction?,
    )

    private companion object {
        const val EXPECTED_COLUMN_NAME = "Expected column name"
        const val EXPECTED_TABLE_NAME = "Expected table name"
        const val EXPECTED_JOIN = "Expected JOIN"
        const val EXPECTED_SAVEPOINT_NAME = "Expected savepoint name"
        const val EXPECTED_CONSTRAINT_NAME = "Expected constraint name"
        const val SAVEPOINT_KEYWORD = "SAVEPOINT"
        const val KEYWORD_KEY = "KEY"
        val ALIAS_RESERVED_WORDS = setOf("LEFT", "RIGHT", "FULL", "NATURAL", "OUTER", "CROSS", "INNER", "JOIN", "USING")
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
