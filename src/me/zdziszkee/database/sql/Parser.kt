package me.zdziszkee.database.sql

import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.ast.Expression
import me.zdziszkee.database.sql.ast.Statement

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
            else -> throw error(peek(), "Expected CREATE, INSERT or SELECT")
        }

    private fun create(): Statement {
        consume(TokenType.TABLE, "Expected TABLE after CREATE")
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = mutableListOf<Statement.Column>()
        do {
            val columnName = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            val type =
                when {
                    match(TokenType.INT) -> ColumnType.INT
                    match(TokenType.TEXT) -> ColumnType.TEXT
                    else -> throw error(peek(), "Expected INT or TEXT")
                }
            columns += Statement.Column(columnName, type)
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after column definitions")
        return Statement.Create(name, columns.toList())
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
        val projection = mutableListOf<Statement.Item>()
        do {
            projection +=
                if (match(TokenType.STAR)) {
                    Statement.Item.Star
                } else {
                    val expression = expression()
                    val alias =
                        if (match(TokenType.AS)) {
                            consume(TokenType.IDENTIFIER, "Expected alias").lexeme
                        } else {
                            null
                        }
                    Statement.Item.Expr(expression, alias)
                }
        } while (match(TokenType.COMMA))
        consume(TokenType.FROM, "Expected FROM")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val where = if (match(TokenType.WHERE)) expression() else null
        return Statement.Select(projection.toList(), table, where)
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

    private fun primary(): Expression =
        when {
            match(TokenType.NUMBER) -> {
                val literal = previous().literal as? Int ?: throw error(previous(), "Expected number literal")
                Expression.Literal(Value.Int(literal))
            }

            match(TokenType.STRING) -> {
                val literal = previous().literal as? String ?: throw error(previous(), "Expected string literal")
                Expression.Literal(Value.Text(literal))
            }

            match(TokenType.IDENTIFIER) -> {
                Expression.Column(previous().lexeme)
            }

            match(TokenType.LPAREN) -> {
                expression().also {
                    consume(TokenType.RPAREN, "Expected ')' after expression")
                }
            }

            else -> {
                throw error(peek(), "Expected expression")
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

    private fun error(
        token: Token,
        message: String,
    ): SqlException = SqlException("$message, found '${token.lexeme}'", token.position)

    private companion object {
        const val EXPECTED_COLUMN_NAME = "Expected column name"
        const val EXPECTED_TABLE_NAME = "Expected table name"
    }
}
