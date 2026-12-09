package me.zdziszkee.database.sql

class Lexer(
    private val source: String,
) {
    private var start = 0
    private var current = 0
    private val tokens = mutableListOf<Token>()

    fun tokenize(): List<Token> {
        while (!isAtEnd()) {
            start = current
            scanToken()
        }
        tokens += Token(TokenType.EOF, "", current)
        return tokens
    }

    private fun scanToken() {
        val c = advance()
        when {
            c.isWhitespace() -> Unit
            c == '-' && match('-') -> skipComment()
            c == '\'' -> string()
            c.isDigit() -> number()
            c.isLetter() || c == '_' -> identifier()
            else -> symbol(c)
        }
    }

    private fun skipComment() {
        while (!isAtEnd() && peek() != '\n') advance()
    }

    private fun symbol(c: Char) {
        when (c) {
            ',' -> add(TokenType.COMMA)
            '(' -> add(TokenType.LPAREN)
            ')' -> add(TokenType.RPAREN)
            ';' -> add(TokenType.SEMICOLON)
            '*' -> add(TokenType.STAR)
            '+' -> add(TokenType.PLUS)
            '-' -> add(TokenType.MINUS)
            '=', '<', '>', '!' -> comparison(c)
            else -> throw error("Unexpected character '$c'")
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
        while (!isAtEnd() && peek() != '\'') advance()
        if (isAtEnd()) throw error("Unterminated string")
        advance()
        val text = source.substring(start + 1, current - 1)
        tokens += Token(TokenType.STRING, source.substring(start, current), start, text)
    }

    private fun number() {
        while (!isAtEnd() && peek().isDigit()) advance()
        val text = source.substring(start, current)
        val value = text.toIntOrNull() ?: throw error("Number out of range: $text")
        tokens += Token(TokenType.NUMBER, text, start, value)
    }

    private fun identifier() {
        while (!isAtEnd() && (peek().isLetterOrDigit() || peek() == '_')) advance()
        val text = source.substring(start, current)
        val type = KEYWORDS[text.uppercase()] ?: TokenType.IDENTIFIER
        tokens += Token(type, text, start)
    }

    private fun match(expected: Char): Boolean {
        if (isAtEnd() || source[current] != expected) return false
        current++
        return true
    }

    private fun peek(): Char = source[current]

    private fun advance(): Char = source[current++]

    private fun isAtEnd(): Boolean = current >= source.length

    private fun add(type: TokenType) = tokens.add(Token(type, source.substring(start, current), start))

    private fun error(message: String) = SqlException(message, start)

    private companion object {
        val KEYWORDS =
            mapOf(
                "CREATE" to TokenType.CREATE,
                "TABLE" to TokenType.TABLE,
                "INSERT" to TokenType.INSERT,
                "INTO" to TokenType.INTO,
                "VALUES" to TokenType.VALUES,
                "SELECT" to TokenType.SELECT,
                "FROM" to TokenType.FROM,
                "WHERE" to TokenType.WHERE,
                "AND" to TokenType.AND,
                "OR" to TokenType.OR,
                "NOT" to TokenType.NOT,
                "AS" to TokenType.AS,
                "INT" to TokenType.INT,
                "TEXT" to TokenType.TEXT,
            )
    }
}
