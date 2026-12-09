package me.zdziszkee.database.sql

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.ast.BinaryExpression
import me.zdziszkee.database.sql.ast.BinaryOperator
import me.zdziszkee.database.sql.ast.ColumnDefinition
import me.zdziszkee.database.sql.ast.ColumnExpression
import me.zdziszkee.database.sql.ast.CreateTableStatement
import me.zdziszkee.database.sql.ast.InsertStatement
import me.zdziszkee.database.sql.ast.LiteralExpression
import me.zdziszkee.database.sql.ast.PrintExpressionVisitor
import me.zdziszkee.database.sql.ast.SelectItem
import me.zdziszkee.database.sql.ast.SelectStatement

private fun parse(sql: String) = Parser(Lexer(sql).tokenize()).parseStatements()

class ParserSpec :
    FunSpec({
        test("parses CREATE TABLE with multiple columns") {
            parse("CREATE TABLE users (id INT, name TEXT);").single() shouldBe
                CreateTableStatement(
                    "users",
                    listOf(
                        ColumnDefinition("id", ColumnType.INT),
                        ColumnDefinition("name", ColumnType.TEXT),
                    ),
                )
        }

        test("parses INSERT with a column list and multiple rows") {
            parse("INSERT INTO users (id, name) VALUES (1, 'alice'), (2, 'bob');").single() shouldBe
                InsertStatement(
                    "users",
                    listOf("id", "name"),
                    listOf(
                        listOf(LiteralExpression(Value.IntValue(1)), LiteralExpression(Value.TextValue("alice"))),
                        listOf(LiteralExpression(Value.IntValue(2)), LiteralExpression(Value.TextValue("bob"))),
                    ),
                )
        }

        test("parses SELECT with star projection and WHERE") {
            val statement = parse("SELECT * FROM users WHERE id > 1;").single()

            statement shouldBe
                SelectStatement(
                    listOf(SelectItem.Star),
                    "users",
                    BinaryExpression(ColumnExpression("id"), BinaryOperator.GT, LiteralExpression(Value.IntValue(1))),
                )
        }

        test("parses SELECT projections with aliases") {
            val statement = parse("SELECT id + 1 AS next FROM users;").single().shouldBeInstanceOf<SelectStatement>()

            statement.projection shouldBe
                listOf(
                    SelectItem.Expr(
                        BinaryExpression(ColumnExpression("id"), BinaryOperator.PLUS, LiteralExpression(Value.IntValue(1))),
                        "next",
                    ),
                )
        }

        test("binds AND tighter than OR and NOT tighter than both") {
            val statement =
                parse("SELECT * FROM t WHERE NOT a = 1 AND b = 2 OR c = 3;")
                    .single()
                    .shouldBeInstanceOf<SelectStatement>()

            statement.where?.accept(PrintExpressionVisitor()) shouldBe "((NOT (a = 1) AND (b = 2)) OR (c = 3))"
        }

        test("parses multiple statements separated by semicolons") {
            parse("CREATE TABLE t (id INT); INSERT INTO t VALUES (1); SELECT * FROM t;").size shouldBe 3
        }

        test("requires a semicolon between statements") {
            val error = shouldThrow<SqlException> { parse("SELECT * FROM a SELECT * FROM b") }

            error.message shouldBe "Expected ';' after statement, found 'SELECT' (at position 16)"
        }

        test("fails on an unknown statement") {
            val error = shouldThrow<SqlException> { parse("UPDATE t SET id = 1;") }

            error.message shouldBe "Expected CREATE, INSERT or SELECT, found 'UPDATE' (at position 0)"
        }

        test("fails on a missing column type") {
            val error = shouldThrow<SqlException> { parse("CREATE TABLE t (id);") }

            error.message shouldBe "Expected INT or TEXT, found ')' (at position 18)"
        }

        test("fails on an unbalanced parenthesis") {
            val error = shouldThrow<SqlException> { parse("SELECT (1 FROM t;") }

            error.message shouldBe "Expected ')' after expression, found 'FROM' (at position 10)"
        }
    })
