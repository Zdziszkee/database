package me.zdziszkee.database.frontend

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.math.BigDecimal

private fun tokens(input: String) = Lexer(input).tokenize()

class LexerSpec :
    FunSpec({
        test("tokenizes a simple SELECT statement") {
            val types = tokens("SELECT * FROM users WHERE id = 1;").map { it.type }

            types shouldBe
                listOf(
                    TokenType.SELECT,
                    TokenType.STAR,
                    TokenType.FROM,
                    TokenType.IDENTIFIER,
                    TokenType.WHERE,
                    TokenType.IDENTIFIER,
                    TokenType.EQUAL,
                    TokenType.NUMBER,
                    TokenType.SEMICOLON,
                    TokenType.END_OF_FILE,
                )
        }

        test("treats keywords case-insensitively") {
            val types = tokens("select Insert into").map { it.type }

            types shouldBe listOf(TokenType.SELECT, TokenType.INSERT, TokenType.INTO, TokenType.END_OF_FILE)
        }

        test("keeps the raw lexeme and the decoded literal for strings") {
            val [type, lexeme, _, literal] = tokens("'hello world'").first()

            type shouldBe TokenType.STRING
            lexeme shouldBe "'hello world'"
            literal shouldBe "hello world"
        }

        test("decodes doubled single quotes inside strings") {
            val token = tokens("'it''s'").first()

            token.literal shouldBe "it's"
        }

        test("lexes blob literals") {
            val token = tokens("x'3031ff'").first()

            token.type shouldBe TokenType.STRING
            (token.literal as ByteArray).contentEquals(byteArrayOf(0x30, 0x31, 0xff.toByte())) shouldBe true
        }

        test("fails on an invalid blob literal") {
            val error = shouldThrow<Failure> { tokens("x'303'") }

            error.message shouldBe "Invalid blob literal (at position 0)"
        }

        test("recognizes BOOL and literal keywords") {
            val types = tokens("BOOL TRUE FALSE NULL").map { it.type }

            types shouldBe
                listOf(
                    TokenType.BOOLEAN,
                    TokenType.TRUE,
                    TokenType.FALSE,
                    TokenType.NULL,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes standard type name synonyms") {
            val types = tokens("INTEGER BOOLEAN CHARACTER").map { it.type }

            types shouldBe
                listOf(
                    TokenType.INTEGER,
                    TokenType.BOOLEAN,
                    TokenType.CHARACTER,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes REAL, FLOAT and DOUBLE as one type keyword") {
            val types = tokens("REAL FLOAT DOUBLE").map { it.type }

            types shouldBe listOf(TokenType.REAL, TokenType.REAL, TokenType.REAL, TokenType.END_OF_FILE)
        }

        test("lexes qualified column references") {
            val types = tokens("t.id").map { it.type }

            types shouldBe listOf(TokenType.IDENTIFIER, TokenType.DOT, TokenType.IDENTIFIER, TokenType.END_OF_FILE)
        }

        test("lexes integer literals") {
            val [type, _, _, literal] = tokens("42").first()

            type shouldBe TokenType.NUMBER
            literal shouldBe 42L
        }

        test("skips line comments") {
            val types = tokens("SELECT 1 -- trailing comment\nFROM t").map { it.type }

            types shouldBe
                listOf(
                    TokenType.SELECT,
                    TokenType.NUMBER,
                    TokenType.FROM,
                    TokenType.IDENTIFIER,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes multi-character operators") {
            val types = tokens("<= >= <> != = < >").map { it.type }

            types shouldBe
                listOf(
                    TokenType.LESS_THAN_OR_EQUAL,
                    TokenType.GREATER_THAN_OR_EQUAL,
                    TokenType.NOT_EQUAL,
                    TokenType.NOT_EQUAL,
                    TokenType.EQUAL,
                    TokenType.LESS_THAN,
                    TokenType.GREATER_THAN,
                    TokenType.END_OF_FILE,
                )
        }

        test("fails on an unterminated string") {
            val error = shouldThrow<Failure> { tokens("'oops") }

            error.message shouldBe "Unterminated string (at position 0)"
        }

        test("tokenizes quoted identifiers") {
            val [type, lexeme, _, _, quoted] = tokens("\"my col\"").first()

            type shouldBe TokenType.IDENTIFIER
            lexeme shouldBe "my col"
            quoted shouldBe true
        }

        test("decodes doubled quotes inside quoted identifiers") {
            val [type, lexeme, _, _, quoted] = tokens("\"say \"\"hi\"\"\"").first()

            type shouldBe TokenType.IDENTIFIER
            lexeme shouldBe "say \"hi\""
            quoted shouldBe true
        }

        test("does not treat quoted keywords as keywords") {
            val [type, lexeme, _, _, quoted] = tokens("\"select\"").first()

            type shouldBe TokenType.IDENTIFIER
            lexeme shouldBe "select"
            quoted shouldBe true
        }

        test("fails on an unterminated quoted identifier") {
            val error = shouldThrow<Failure> { tokens("\"oops") }

            error.message shouldBe "Unterminated quoted identifier (at position 0)"
        }

        test("fails on an empty quoted identifier") {
            val error = shouldThrow<Failure> { tokens("\"\"") }

            error.message shouldBe "Empty quoted identifier (at position 0)"
        }

        test("tokenizes question marks as placeholders") {
            tokens("?").first().type shouldBe TokenType.QUESTION
        }

        test("fails on an unexpected character") {
            val error = shouldThrow<Failure> { tokens("@") }

            error.message shouldBe "Unexpected character '@' (at position 0)"
        }

        test("fails on a number that does not fit a Long") {
            val error = shouldThrow<Failure> { tokens("9999999999999999999") }

            error.message shouldBe "Number out of range: 9999999999999999999 (at position 0)"
        }

        test("recognizes DISTINCT, ALL and HAVING keywords") {
            val types = tokens("DISTINCT ALL HAVING").map { it.type }

            types shouldBe listOf(TokenType.DISTINCT, TokenType.ALL, TokenType.HAVING, TokenType.END_OF_FILE)
        }

        test("recognizes set operation and join keywords") {
            val types = tokens("UNION INTERSECT EXCEPT LEFT RIGHT FULL OUTER CROSS NATURAL").map { it.type }

            types shouldBe
                listOf(
                    TokenType.UNION,
                    TokenType.INTERSECT,
                    TokenType.EXCEPT,
                    TokenType.LEFT,
                    TokenType.RIGHT,
                    TokenType.FULL,
                    TokenType.OUTER,
                    TokenType.CROSS,
                    TokenType.NATURAL,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes constraint keywords") {
            val types = tokens("PRIMARY UNIQUE CHECK DEFAULT REFERENCES CONSTRAINT FOREIGN").map { it.type }

            types shouldBe
                listOf(
                    TokenType.PRIMARY,
                    TokenType.UNIQUE,
                    TokenType.CHECK,
                    TokenType.DEFAULT,
                    TokenType.REFERENCES,
                    TokenType.CONSTRAINT,
                    TokenType.FOREIGN,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes temporal and sized type keywords") {
            val types = tokens("DATE TIME TIMESTAMP VARCHAR CHAR DECIMAL NUMERIC").map { it.type }

            types shouldBe
                listOf(
                    TokenType.DATE,
                    TokenType.TIME,
                    TokenType.TIMESTAMP,
                    TokenType.VARCHAR,
                    TokenType.CHARACTER,
                    TokenType.DECIMAL,
                    TokenType.NUMERIC,
                    TokenType.END_OF_FILE,
                )
        }

        test("recognizes VIEW and ALTER keywords") {
            val types = tokens("VIEW ALTER").map { it.type }

            types shouldBe listOf(TokenType.VIEW, TokenType.ALTER, TokenType.END_OF_FILE)
        }

        test("lexes decimal literals") {
            val [type, lexeme, _, literal] = tokens("1.50").first()

            type shouldBe TokenType.NUMBER
            lexeme shouldBe "1.50"
            literal shouldBe BigDecimal("1.50")
        }

        test("recognizes multi-character and arithmetic operators ||, / and %") {
            val types = tokens("|| / %").map { it.type }

            types shouldBe listOf(TokenType.CONCATENATE, TokenType.SLASH, TokenType.PERCENT, TokenType.END_OF_FILE)
        }
    })
