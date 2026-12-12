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
        tokens += Token(TokenType.END_OF_FILE, "", current)
        return tokens.toList()
    }

    private fun scan() {
        val character = advance()
        when {
            character.isWhitespace() -> {}

            character == '-' && match('-') -> {
                skip()
            }

            character == '\'' -> {
                string()
            }

            character == '"' -> {
                quotedIdentifier()
            }

            character.isDigit() -> {
                number()
            }

            character.isLetter() || character == '_' -> {
                if ((character == 'x' || character == 'X') && !end() && peek() == '\'') blobString() else identifier()
            }

            else -> {
                symbol(character)
            }
        }
    }

    private fun skip() {
        while (!end() && peek() != '\n') advance()
    }

    private fun symbol(character: Char) {
        if (isComparisonCharacter(character)) {
            comparison(character)
        } else if (character == '|') {
            concatenate()
        } else {
            simple(character)
        }
    }

    private fun isComparisonCharacter(character: Char): Boolean =
        character == '=' || character == '<' || character == '>' || character == '!'

    private fun concatenate() {
        if (match('|')) add(TokenType.CONCATENATE) else throw error("Unexpected character '|'")
    }

    private fun simple(character: Char) {
        when (character) {
            ',' -> {
                add(TokenType.COMMA)
            }

            '(' -> {
                add(TokenType.LEFT_PARENTHESIS)
            }

            ')' -> {
                add(TokenType.RIGHT_PARENTHESIS)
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

            '?' -> {
                add(TokenType.QUESTION)
            }

            else -> {
                throw error("Unexpected character '$character'")
            }
        }
    }

    private fun comparison(character: Char) {
        when (character) {
            '=' -> {
                add(TokenType.EQUAL)
            }

            '!' -> {
                if (match('=')) add(TokenType.NOT_EQUAL) else throw error("Unexpected character '!'")
            }

            '<' -> {
                when {
                    match('=') -> add(TokenType.LESS_THAN_OR_EQUAL)
                    match('>') -> add(TokenType.NOT_EQUAL)
                    else -> add(TokenType.LESS_THAN)
                }
            }

            '>' -> {
                if (match('=')) add(TokenType.GREATER_THAN_OR_EQUAL) else add(TokenType.GREATER_THAN)
            }

            else -> {
                throw error("Unexpected character '$character'")
            }
        }
    }

    private fun string() {
        val literal = StringBuilder()
        while (!end()) {
            val character = advance()
            if (character == '\'') {
                if (!end() && peek() == '\'') {
                    advance()
                    literal.append('\'')
                } else {
                    tokens += Token(TokenType.STRING, text(), start, literal.toString())
                    return
                }
            } else {
                literal.append(character)
            }
        }
        throw error("Unterminated string")
    }

    private fun blobString() {
        advance()
        val digits = StringBuilder()
        while (!end() && peek() != '\'') {
            digits.append(advance())
        }
        if (end()) throw error("Unterminated blob literal")
        advance()
        val hex = digits.toString()
        if (hex.length % 2 != 0 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
            throw error("Invalid blob literal")
        }
        val bytes = ByteArray(hex.length / 2) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        tokens += Token(TokenType.STRING, text(), start, bytes)
    }

    private fun quotedIdentifier() {
        val identifier = StringBuilder()
        while (!end()) {
            val character = advance()
            if (character == '"') {
                if (!end() && peek() == '"') {
                    advance()
                    identifier.append('"')
                } else {
                    if (identifier.isEmpty()) throw error("Empty quoted identifier")
                    tokens += Token(TokenType.IDENTIFIER, identifier.toString(), start, quoted = true)
                    return
                }
            } else {
                identifier.append(character)
            }
        }
        throw error("Unterminated quoted identifier")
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
                lexeme.toLongOrNull() ?: throw error("Number out of range: $lexeme")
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

    internal companion object {
        val KEYWORDS =
            mapOf(
                "CREATE" to TokenType.CREATE,
                "TABLE" to TokenType.TABLE,
                "INDEX" to TokenType.INDEX,
                "REINDEX" to TokenType.REINDEX,
                "INSERT" to TokenType.INSERT,
                "REPLACE" to TokenType.REPLACE,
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
                "ASC" to TokenType.ASCENDING,
                "DESC" to TokenType.DESCENDING,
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
                "INT" to TokenType.INTEGER,
                "INTEGER" to TokenType.INTEGER,
                "REAL" to TokenType.REAL,
                "FLOAT" to TokenType.REAL,
                "DOUBLE" to TokenType.REAL,
                "TEXT" to TokenType.TEXT,
                "BOOL" to TokenType.BOOLEAN,
                "BOOLEAN" to TokenType.BOOLEAN,
                "VARCHAR" to TokenType.VARCHAR,
                "CHAR" to TokenType.CHARACTER,
                "CHARACTER" to TokenType.CHARACTER,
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
