package me.zdziszkee.database.frontend

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class LexerSpec :
    FunSpec({
        test("tokenizes a simple SELECT statement") {
            val types = Lexer("SELECT * FROM users WHERE id = 1;").tokenize().map { it.type }

            types shouldBe
                listOf(
                    TokenType.SELECT,
                    TokenType.STAR,
                    TokenType.FROM,
                    TokenType.IDENTIFIER,
                    TokenType.WHERE,
                    TokenType.IDENTIFIER,
                    TokenType.EQ,
                    TokenType.NUMBER,
                    TokenType.SEMICOLON,
                    TokenType.EOF,
                )
        }

        test("treats keywords case-insensitively") {
            val types = Lexer("select Insert into").tokenize().map { it.type }

            types shouldBe listOf(TokenType.SELECT, TokenType.INSERT, TokenType.INTO, TokenType.EOF)
        }

        test("keeps the raw lexeme and the decoded literal for strings") {
            val token = Lexer("'hello world'").tokenize().first()

            token.type shouldBe TokenType.STRING
            token.lexeme shouldBe "'hello world'"
            token.literal shouldBe "hello world"
        }

        test("decodes doubled single quotes inside strings") {
            val token = Lexer("'it''s'").tokenize().first()

            token.literal shouldBe "it's"
        }

        test("recognizes BOOL and literal keywords") {
            val types = Lexer("BOOL TRUE FALSE NULL").tokenize().map { it.type }

            types shouldBe
                listOf(
                    TokenType.BOOL,
                    TokenType.TRUE,
                    TokenType.FALSE,
                    TokenType.NULL,
                    TokenType.EOF,
                )
        }

        test("lexes qualified column references") {
            val types = Lexer("t.id").tokenize().map { it.type }

            types shouldBe listOf(TokenType.IDENTIFIER, TokenType.DOT, TokenType.IDENTIFIER, TokenType.EOF)
        }

        test("lexes integer literals") {
            val token = Lexer("42").tokenize().first()

            token.type shouldBe TokenType.NUMBER
            token.literal shouldBe 42
        }

        test("skips line comments") {
            val types = Lexer("SELECT 1 -- trailing comment\nFROM t").tokenize().map { it.type }

            types shouldBe
                listOf(
                    TokenType.SELECT,
                    TokenType.NUMBER,
                    TokenType.FROM,
                    TokenType.IDENTIFIER,
                    TokenType.EOF,
                )
        }

        test("recognizes multi-character operators") {
            val types = Lexer("<= >= <> != = < >").tokenize().map { it.type }

            types shouldBe
                listOf(
                    TokenType.LTE,
                    TokenType.GTE,
                    TokenType.NEQ,
                    TokenType.NEQ,
                    TokenType.EQ,
                    TokenType.LT,
                    TokenType.GT,
                    TokenType.EOF,
                )
        }

        test("fails on an unterminated string") {
            val error = shouldThrow<SqlException> { Lexer("'oops").tokenize() }

            error.message shouldBe "Unterminated string (at position 0)"
        }

        test("fails on an unexpected character") {
            val error = shouldThrow<SqlException> { Lexer("@").tokenize() }

            error.message shouldBe "Unexpected character '@' (at position 0)"
        }

        test("fails on a number that does not fit an Int") {
            val error = shouldThrow<SqlException> { Lexer("99999999999").tokenize() }

            error.message shouldBe "Number out of range: 99999999999 (at position 0)"
        }
    })
