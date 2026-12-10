package me.zdziszkee.database.frontend

import java.math.BigDecimal

class Lexer(
    private val source: String,
) {
    private var start = 0
    private var current = 0
    private val tokens = mutableListOf<Token>()

    fun tokenize(): List<Token> {
        start = 0
        current = 0
        tokens.clear()
        while (!end()) {
            start = current
            scan()
        }
        tokens += Token(TokenType.EOF, "", current)
        return tokens.toList()
    }

    private fun scan() {
        val c = advance()
        when {
            c.isWhitespace() -> Unit
            c == '-' && match('-') -> skip()
            c == '\'' -> string()
            c.isDigit() -> number()
            c.isLetter() || c == '_' -> identifier()
            else -> symbol(c)
        }
    }

    private fun skip() {
        while (!end() && peek() != '\n') advance()
    }

    private fun symbol(c: Char) {
        if (isComparisonChar(c)) {
            comparison(c)
        } else if (c == '|') {
            concat()
        } else {
            simple(c)
        }
    }

    private fun isComparisonChar(c: Char): Boolean = c == '=' || c == '<' || c == '>' || c == '!'

    private fun concat() {
        if (match('|')) add(TokenType.CONCAT) else throw error("Unexpected character '|'")
    }

    private fun simple(c: Char) {
        when (c) {
            ',' -> {
                add(TokenType.COMMA)
            }

            '(' -> {
                add(TokenType.LPAREN)
            }

            ')' -> {
                add(TokenType.RPAREN)
            }

            ';' -> {
                add(TokenType.SEMICOLON)
            }

            '*' -> {
                add(TokenType.STAR)
            }

            '.' -> {
                add(TokenType.DOT)
            }

            '+' -> {
                add(TokenType.PLUS)
            }

            '-' -> {
                add(TokenType.MINUS)
            }

            '/' -> {
                add(TokenType.SLASH)
            }

            '%' -> {
                add(TokenType.PERCENT)
            }

            else -> {
                throw error("Unexpected character '$c'")
            }
        }
    }

    private fun comparison(c: Char) {
        when (c) {
            '=' -> {
                add(TokenType.EQ)
            }

            '!' -> {
                if (match('=')) add(TokenType.NEQ) else throw error("Unexpected character '!'")
            }

            '<' -> {
                when {
                    match('=') -> add(TokenType.LTE)
                    match('>') -> add(TokenType.NEQ)
                    else -> add(TokenType.LT)
                }
            }

            '>' -> {
                if (match('=')) add(TokenType.GTE) else add(TokenType.GT)
            }

            else -> {
                throw error("Unexpected character '$c'")
            }
        }
    }

    private fun string() {
        val literal = StringBuilder()
        while (!end()) {
            val c = advance()
            if (c == '\'') {
                if (!end() && peek() == '\'') {
                    advance()
                    literal.append('\'')
                } else {
                    tokens += Token(TokenType.STRING, text(), start, literal.toString())
                    return
                }
            } else {
                literal.append(c)
            }
        }
        throw error("Unterminated string")
    }

    private fun number() {
        digits()
        val hasFraction = fraction()
        val hasExponent = exponent()
        emit(hasFraction || hasExponent)
    }

    private fun digits() {
        while (!end() && peek().isDigit()) advance()
    }

    private fun fraction(): Boolean {
        if (!hasFractionAhead()) return false
        advance()
        digits()
        return true
    }

    private fun hasFractionAhead(): Boolean =
        !end() &&
            peek() == '.' &&
            current + 1 < source.length &&
            source[current + 1].isDigit()

    private fun exponent(): Boolean {
        if (!isExponentStart()) return false
        advance()
        sign()
        digits()
        return true
    }

    private fun isExponentStart(): Boolean {
        if (end()) return false
        if (peek() != 'e' && peek() != 'E') return false
        return exponentDigitAhead()
    }

    private fun exponentDigitAhead(): Boolean {
        var index = current + 1
        if (
            index < source.length &&
            (source[index] == '+' || source[index] == '-')
        ) {
            index++
        }
        return index < source.length && source[index].isDigit()
    }

    private fun sign() {
        if (!end() && (peek() == '+' || peek() == '-')) advance()
    }

    private fun emit(isDecimal: Boolean) {
        val lexeme = text()
        val value: Any =
            if (isDecimal) {
                BigDecimal(lexeme)
            } else {
                lexeme.toIntOrNull() ?: throw error("Number out of range: $lexeme")
            }
        tokens += Token(TokenType.NUMBER, lexeme, start, value)
    }

    private fun identifier() {
        while (!end() && (peek().isLetterOrDigit() || peek() == '_')) advance()
        val lexeme = text()
        val type = KEYWORDS[lexeme.uppercase()] ?: TokenType.IDENTIFIER
        tokens += Token(type, lexeme, start)
    }

    private fun match(expected: Char): Boolean {
        if (end() || source[current] != expected) return false
        current++
        return true
    }

    private fun peek(): Char = source[current]

    private fun advance(): Char = source[current++]

    private fun end(): Boolean = current >= source.length

    private fun add(type: TokenType) {
        tokens.add(Token(type, text(), start))
    }

    private fun text(): String = source.substring(start, current)

    private fun error(message: String) = Failure(message, start)

    private companion object {
        val KEYWORDS =
            mapOf(
                "CREATE" to TokenType.CREATE,
                "TABLE" to TokenType.TABLE,
                "INDEX" to TokenType.INDEX,
                "INSERT" to TokenType.INSERT,
                "INTO" to TokenType.INTO,
                "VALUES" to TokenType.VALUES,
                "SELECT" to TokenType.SELECT,
                "DISTINCT" to TokenType.DISTINCT,
                "ALL" to TokenType.ALL,
                "FROM" to TokenType.FROM,
                "WHERE" to TokenType.WHERE,
                "GROUP" to TokenType.GROUP,
                "BY" to TokenType.BY,
                "HAVING" to TokenType.HAVING,
                "ORDER" to TokenType.ORDER,
                "ASC" to TokenType.ASC,
                "DESC" to TokenType.DESC,
                "LIMIT" to TokenType.LIMIT,
                "JOIN" to TokenType.JOIN,
                "INNER" to TokenType.INNER,
                "LEFT" to TokenType.LEFT,
                "RIGHT" to TokenType.RIGHT,
                "FULL" to TokenType.FULL,
                "OUTER" to TokenType.OUTER,
                "CROSS" to TokenType.CROSS,
                "NATURAL" to TokenType.NATURAL,
                "ON" to TokenType.ON,
                "UPDATE" to TokenType.UPDATE,
                "SET" to TokenType.SET,
                "DELETE" to TokenType.DELETE,
                "DROP" to TokenType.DROP,
                "ALTER" to TokenType.ALTER,
                "ADD" to TokenType.ADD,
                "COLUMN" to TokenType.COLUMN,
                "BEGIN" to TokenType.BEGIN,
                "COMMIT" to TokenType.COMMIT,
                "ROLLBACK" to TokenType.ROLLBACK,
                "UNION" to TokenType.UNION,
                "INTERSECT" to TokenType.INTERSECT,
                "EXCEPT" to TokenType.EXCEPT,
                "AND" to TokenType.AND,
                "OR" to TokenType.OR,
                "NOT" to TokenType.NOT,
                "AS" to TokenType.AS,
                "IS" to TokenType.IS,
                "IN" to TokenType.IN,
                "BETWEEN" to TokenType.BETWEEN,
                "LIKE" to TokenType.LIKE,
                "EXISTS" to TokenType.EXISTS,
                "ESCAPE" to TokenType.ESCAPE,
                "ANY" to TokenType.ANY,
                "SOME" to TokenType.SOME,
                "CASE" to TokenType.CASE,
                "WHEN" to TokenType.WHEN,
                "THEN" to TokenType.THEN,
                "ELSE" to TokenType.ELSE,
                "END" to TokenType.END,
                "CAST" to TokenType.CAST,
                "PRIMARY" to TokenType.PRIMARY,
                "FOREIGN" to TokenType.FOREIGN,
                "REFERENCES" to TokenType.REFERENCES,
                "UNIQUE" to TokenType.UNIQUE,
                "CHECK" to TokenType.CHECK,
                "DEFAULT" to TokenType.DEFAULT,
                "CONSTRAINT" to TokenType.CONSTRAINT,
                "VIEW" to TokenType.VIEW,
                "INT" to TokenType.INT,
                "TEXT" to TokenType.TEXT,
                "BOOL" to TokenType.BOOL,
                "VARCHAR" to TokenType.VARCHAR,
                "CHAR" to TokenType.CHAR,
                "DECIMAL" to TokenType.DECIMAL,
                "NUMERIC" to TokenType.NUMERIC,
                "DATE" to TokenType.DATE,
                "TIME" to TokenType.TIME,
                "TIMESTAMP" to TokenType.TIMESTAMP,
                "TRUE" to TokenType.TRUE,
                "FALSE" to TokenType.FALSE,
                "NULL" to TokenType.NULL,
            )
    }
}
