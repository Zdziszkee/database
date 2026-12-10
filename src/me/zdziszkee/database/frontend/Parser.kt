package me.zdziszkee.database.frontend

import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.storage.Value

class Parser(
    private val tokens: List<Token>,
) {
    private var current = 0

    fun parseStatements(): List<Statement> {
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
            match(TokenType.SELECT) -> select()
            match(TokenType.UPDATE) -> update()
            match(TokenType.DELETE) -> delete()
            match(TokenType.DROP) -> drop()
            match(TokenType.BEGIN) -> Statement.Begin
            match(TokenType.COMMIT) -> Statement.Commit
            match(TokenType.ROLLBACK) -> Statement.Rollback
            else -> throw error(peek(), "Expected a statement")
        }

    private fun create(): Statement {
        if (match(TokenType.INDEX)) return createIndex()
        consume(TokenType.TABLE, "Expected TABLE or INDEX after CREATE")
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = mutableListOf<Statement.Column>()
        do {
            val columnName = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            val type =
                when {
                    match(TokenType.INT) -> ColumnType.INT
                    match(TokenType.TEXT) -> ColumnType.TEXT
                    match(TokenType.BOOL) -> ColumnType.BOOL
                    else -> throw error(peek(), "Expected INT, TEXT or BOOL")
                }
            columns += Statement.Column(columnName, type)
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after column definitions")
        return Statement.Create(name, columns.toList())
    }

    private fun createIndex(): Statement {
        val name = consume(TokenType.IDENTIFIER, "Expected index name").lexeme
        consume(TokenType.ON, "Expected ON after index name")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = mutableListOf<String>()
        do {
            columns += consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after index columns")
        return Statement.CreateIndex(name, table, columns.toList())
    }

    private fun drop(): Statement =
        when {
            match(TokenType.TABLE) -> Statement.DropTable(consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme)
            match(TokenType.INDEX) -> Statement.DropIndex(consume(TokenType.IDENTIFIER, "Expected index name").lexeme)
            else -> throw error(peek(), "Expected TABLE or INDEX after DROP")
        }

    private fun insert(): Statement {
        consume(TokenType.INTO, "Expected INTO after INSERT")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val columns =
            if (match(TokenType.LPAREN)) {
                val names = mutableListOf<String>()
                do {
                    names += consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
                } while (match(TokenType.COMMA))
                consume(TokenType.RPAREN, "Expected ')' after column list")
                names
            } else {
                null
            }
        consume(TokenType.VALUES, "Expected VALUES")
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
        return Statement.Insert(table, columns?.toList(), rows.map { it.toList() })
    }

    private fun select(): Statement {
        val projection = projection()
        consume(TokenType.FROM, "Expected FROM")
        val from = tableRef()
        val joins = joins()
        val where = if (match(TokenType.WHERE)) expression() else null
        val groupBy = groupBy()
        val orderBy = orderBy()
        val limit = if (match(TokenType.LIMIT)) limit() else null
        return Statement.Select(projection, from, joins, where, groupBy, orderBy, limit)
    }

    private fun projection(): List<Statement.Item> {
        val projection = mutableListOf<Statement.Item>()
        do {
            projection +=
                if (match(TokenType.STAR)) {
                    Statement.Item.Star
                } else {
                    val expression = expression()
                    val alias = if (match(TokenType.AS)) consume(TokenType.IDENTIFIER, "Expected alias").lexeme else null
                    Statement.Item.Expr(expression, alias)
                }
        } while (match(TokenType.COMMA))
        return projection.toList()
    }

    private fun joins(): List<Statement.Join> {
        val joins = mutableListOf<Statement.Join>()
        while (true) {
            when {
                match(TokenType.INNER) -> {
                    consume(TokenType.JOIN, "Expected JOIN")
                    join(joins)
                }

                match(TokenType.JOIN) -> {
                    join(joins)
                }

                check(TokenType.IDENTIFIER) && peek().lexeme.uppercase() in JOIN_MODIFIERS -> {
                    throw error(peek(), "Only INNER JOIN is supported")
                }

                else -> {
                    return joins.toList()
                }
            }
        }
    }

    private fun join(joins: MutableList<Statement.Join>) {
        val table = tableRef()
        consume(TokenType.ON, "Expected ON after join target")
        joins += Statement.Join(table, expression())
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
            val expression = expression()
            val descending =
                when {
                    match(TokenType.ASC) -> false
                    match(TokenType.DESC) -> true
                    else -> false
                }
            items += Statement.OrderItem(expression, descending)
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
        consume(TokenType.SET, "Expected SET after table name")
        val assignments = mutableListOf<Statement.Assignment>()
        do {
            val column = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            consume(TokenType.EQ, "Expected '=' after column name")
            assignments += Statement.Assignment(column, expression())
        } while (match(TokenType.COMMA))
        val where = if (match(TokenType.WHERE)) expression() else null
        return Statement.Update(table, assignments.toList(), where)
    }

    private fun delete(): Statement {
        consume(TokenType.FROM, "Expected FROM after DELETE")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val where = if (match(TokenType.WHERE)) expression() else null
        return Statement.Delete(table, where)
    }

    private fun tableRef(): Statement.TableRef {
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val alias =
            when {
                match(TokenType.AS) -> consume(TokenType.IDENTIFIER, "Expected alias").lexeme
                check(TokenType.IDENTIFIER) && peek().lexeme.uppercase() !in JOIN_MODIFIERS -> advance().lexeme
                else -> null
            }
        return Statement.TableRef(name, alias)
    }

    private fun expression(): Expression = orExpression()

    private fun orExpression(): Expression {
        var expression = andExpression()
        while (match(TokenType.OR)) {
            expression = Expression.Binary(expression, Expression.Operator.OR, andExpression())
        }
        return expression
    }

    private fun andExpression(): Expression {
        var expression = notExpression()
        while (match(TokenType.AND)) {
            expression = Expression.Binary(expression, Expression.Operator.AND, notExpression())
        }
        return expression
    }

    private fun notExpression(): Expression = if (match(TokenType.NOT)) Expression.Not(notExpression()) else comparison()

    private fun comparison(): Expression {
        val left = additive()
        val operator =
            when {
                match(TokenType.EQ) -> Expression.Operator.EQ
                match(TokenType.NEQ) -> Expression.Operator.NEQ
                match(TokenType.LT) -> Expression.Operator.LT
                match(TokenType.LTE) -> Expression.Operator.LTE
                match(TokenType.GT) -> Expression.Operator.GT
                match(TokenType.GTE) -> Expression.Operator.GTE
                else -> return left
            }
        return Expression.Binary(left, operator, additive())
    }

    private fun additive(): Expression {
        var expression = primary()
        while (true) {
            expression =
                when {
                    match(TokenType.PLUS) -> Expression.Binary(expression, Expression.Operator.PLUS, primary())
                    match(TokenType.MINUS) -> Expression.Binary(expression, Expression.Operator.MINUS, primary())
                    else -> return expression
                }
        }
    }

    private fun primary(): Expression {
        if (match(TokenType.IDENTIFIER)) return identifier()
        if (match(TokenType.LPAREN)) return parenthesized()
        return literal()
    }

    private fun identifier(): Expression {
        val name = previous().lexeme
        return when {
            match(TokenType.DOT) -> Expression.Column(consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme, name)
            match(TokenType.LPAREN) -> function(name)
            else -> Expression.Column(name)
        }
    }

    private fun parenthesized(): Expression {
        val expression = expression()
        consume(TokenType.RPAREN, "Expected ')' after expression")
        return expression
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
                val literal = previous().literal as? Int ?: throw error(previous(), "Expected number literal")
                Expression.Literal(Value.Int(literal))
            }

            match(TokenType.STRING) -> {
                val literal = previous().literal as? String ?: throw error(previous(), "Expected string literal")
                Expression.Literal(Value.Text(literal))
            }

            else -> {
                throw error(peek(), "Expected expression")
            }
        }

    private fun function(name: String): Expression.Function {
        if (match(TokenType.STAR)) {
            consume(TokenType.RPAREN, "Expected ')' after '*'")
            return Expression.Function(name, emptyList(), star = true)
        }
        val arguments = mutableListOf<Expression>()
        if (!check(TokenType.RPAREN)) {
            do {
                arguments += expression()
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RPAREN, "Expected ')' after function arguments")
        return Expression.Function(name, arguments.toList())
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

    private fun error(
        token: Token,
        message: String,
    ): SqlException = SqlException("$message, found '${token.lexeme}'", token.position)

    private companion object {
        const val EXPECTED_COLUMN_NAME = "Expected column name"
        const val EXPECTED_TABLE_NAME = "Expected table name"
        val JOIN_MODIFIERS = setOf("LEFT", "RIGHT", "FULL", "NATURAL", "OUTER", "CROSS")
    }
}
