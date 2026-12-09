package me.zdziszkee.database.sql

import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.ast.BinaryExpression
import me.zdziszkee.database.sql.ast.BinaryOperator
import me.zdziszkee.database.sql.ast.ColumnDefinition
import me.zdziszkee.database.sql.ast.ColumnExpression
import me.zdziszkee.database.sql.ast.CreateTableStatement
import me.zdziszkee.database.sql.ast.Expression
import me.zdziszkee.database.sql.ast.InsertStatement
import me.zdziszkee.database.sql.ast.LiteralExpression
import me.zdziszkee.database.sql.ast.NotExpression
import me.zdziszkee.database.sql.ast.SelectItem
import me.zdziszkee.database.sql.ast.SelectStatement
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
            match(TokenType.CREATE) -> createTable()
            match(TokenType.INSERT) -> insert()
            match(TokenType.SELECT) -> select()
            else -> throw error(peek(), "Expected CREATE, INSERT or SELECT")
        }

    private fun createTable(): Statement {
        consume(TokenType.TABLE, "Expected TABLE after CREATE")
        val name = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        consume(TokenType.LPAREN, "Expected '(' after table name")
        val columns = mutableListOf<ColumnDefinition>()
        do {
            val columnName = consume(TokenType.IDENTIFIER, EXPECTED_COLUMN_NAME).lexeme
            val type =
                when {
                    match(TokenType.INT) -> ColumnType.INT
                    match(TokenType.TEXT) -> ColumnType.TEXT
                    else -> throw error(peek(), "Expected INT or TEXT")
                }
            columns += ColumnDefinition(columnName, type)
        } while (match(TokenType.COMMA))
        consume(TokenType.RPAREN, "Expected ')' after column definitions")
        return CreateTableStatement(name, columns.toList())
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
        return InsertStatement(table, columns?.toList(), rows.map { it.toList() })
    }

    private fun select(): Statement {
        val projection = mutableListOf<SelectItem>()
        do {
            projection +=
                if (match(TokenType.STAR)) {
                    SelectItem.Star
                } else {
                    val expression = expression()
                    val alias =
                        if (match(TokenType.AS)) {
                            consume(TokenType.IDENTIFIER, "Expected alias").lexeme
                        } else {
                            null
                        }
                    SelectItem.Expr(expression, alias)
                }
        } while (match(TokenType.COMMA))
        consume(TokenType.FROM, "Expected FROM")
        val table = consume(TokenType.IDENTIFIER, EXPECTED_TABLE_NAME).lexeme
        val where = if (match(TokenType.WHERE)) expression() else null
        return SelectStatement(projection.toList(), table, where)
    }

    private fun expression(): Expression = orExpression()

    private fun orExpression(): Expression {
        var expression = andExpression()
        while (match(TokenType.OR)) {
            expression = BinaryExpression(expression, BinaryOperator.OR, andExpression())
        }
        return expression
    }

    private fun andExpression(): Expression {
        var expression = notExpression()
        while (match(TokenType.AND)) {
            expression = BinaryExpression(expression, BinaryOperator.AND, notExpression())
        }
        return expression
    }

    private fun notExpression(): Expression = if (match(TokenType.NOT)) NotExpression(notExpression()) else comparison()

    private fun comparison(): Expression {
        val left = additive()
        val operator =
            when {
                match(TokenType.EQ) -> BinaryOperator.EQ
                match(TokenType.NEQ) -> BinaryOperator.NEQ
                match(TokenType.LT) -> BinaryOperator.LT
                match(TokenType.LTE) -> BinaryOperator.LTE
                match(TokenType.GT) -> BinaryOperator.GT
                match(TokenType.GTE) -> BinaryOperator.GTE
                else -> return left
            }
        return BinaryExpression(left, operator, additive())
    }

    private fun additive(): Expression {
        var expression = primary()
        while (true) {
            expression =
                when {
                    match(TokenType.PLUS) -> BinaryExpression(expression, BinaryOperator.PLUS, primary())
                    match(TokenType.MINUS) -> BinaryExpression(expression, BinaryOperator.MINUS, primary())
                    else -> return expression
                }
        }
    }

    private fun primary(): Expression =
        when {
            match(TokenType.NUMBER) -> {
                val literal = previous().literal as? Int ?: throw error(previous(), "Expected number literal")
                LiteralExpression(Value.IntValue(literal))
            }

            match(TokenType.STRING) -> {
                val literal = previous().literal as? String ?: throw error(previous(), "Expected string literal")
                LiteralExpression(Value.TextValue(literal))
            }

            match(TokenType.IDENTIFIER) -> {
                ColumnExpression(previous().lexeme)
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
