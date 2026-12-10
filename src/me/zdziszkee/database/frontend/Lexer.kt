package me.zdziszkee.database.frontend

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
        while (!isAtEnd()) {
            start = current
            scanToken()
        }
        tokens += Token(TokenType.EOF, "", current)
        return tokens.toList()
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
            '.' -> add(TokenType.DOT)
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
        val literal = StringBuilder()
        while (!isAtEnd()) {
            val c = advance()
            if (c == '\'') {
                if (!isAtEnd() && peek() == '\'') {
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
        while (!isAtEnd() && peek().isDigit()) advance()
        val lexeme = text()
        val value = lexeme.toIntOrNull() ?: throw error("Number out of range: $lexeme")
        tokens += Token(TokenType.NUMBER, lexeme, start, value)
    }

    private fun identifier() {
        while (!isAtEnd() && (peek().isLetterOrDigit() || peek() == '_')) advance()
        val lexeme = text()
        val type = KEYWORDS[lexeme.uppercase()] ?: TokenType.IDENTIFIER
        tokens += Token(type, lexeme, start)
    }

    private fun match(expected: Char): Boolean {
        if (isAtEnd() || source[current] != expected) return false
        current++
        return true
    }

    private fun peek(): Char = source[current]

    private fun advance(): Char = source[current++]

    private fun isAtEnd(): Boolean = current >= source.length

    private fun add(type: TokenType) {
        tokens.add(Token(type, text(), start))
    }

    private fun text(): String = source.substring(start, current)

    private fun error(message: String) = SqlException(message, start)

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
                "FROM" to TokenType.FROM,
                "WHERE" to TokenType.WHERE,
                "GROUP" to TokenType.GROUP,
                "BY" to TokenType.BY,
                "ORDER" to TokenType.ORDER,
                "ASC" to TokenType.ASC,
                "DESC" to TokenType.DESC,
                "LIMIT" to TokenType.LIMIT,
                "JOIN" to TokenType.JOIN,
                "INNER" to TokenType.INNER,
                "ON" to TokenType.ON,
                "UPDATE" to TokenType.UPDATE,
                "SET" to TokenType.SET,
                "DELETE" to TokenType.DELETE,
                "DROP" to TokenType.DROP,
                "BEGIN" to TokenType.BEGIN,
                "COMMIT" to TokenType.COMMIT,
                "ROLLBACK" to TokenType.ROLLBACK,
                "AND" to TokenType.AND,
                "OR" to TokenType.OR,
                "NOT" to TokenType.NOT,
                "AS" to TokenType.AS,
                "INT" to TokenType.INT,
                "TEXT" to TokenType.TEXT,
                "BOOL" to TokenType.BOOL,
                "TRUE" to TokenType.TRUE,
                "FALSE" to TokenType.FALSE,
                "NULL" to TokenType.NULL,
            )
    }
}
