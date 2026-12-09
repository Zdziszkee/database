package me.zdziszkee.database.sql

enum class TokenType {
    IDENTIFIER,
    NUMBER,
    STRING,

    CREATE,
    TABLE,
    INSERT,
    INTO,
    VALUES,
    SELECT,
    FROM,
    WHERE,
    AND,
    OR,
    NOT,
    AS,
    INT,
    TEXT,

    COMMA,
    LPAREN,
    RPAREN,
    SEMICOLON,
    STAR,
    EQ,
    NEQ,
    LT,
    LTE,
    GT,
    GTE,
    PLUS,
    MINUS,

    EOF,
}

data class Token(
    val type: TokenType,
    val lexeme: String,
    val position: Int,
    val literal: Any? = null,
)
