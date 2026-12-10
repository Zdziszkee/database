package me.zdziszkee.database.frontend

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.storage.Value

private fun parse(sql: String) = Parser(Lexer(sql).tokenize()).parseStatements()

class ParserSpec :
    FunSpec({
        test("parses CREATE TABLE with multiple columns") {
            parse("CREATE TABLE users (id INT, name TEXT);").single() shouldBe
                Statement.Create(
                    "users",
                    listOf(
                        Statement.Column("id", ColumnType.INT),
                        Statement.Column("name", ColumnType.TEXT),
                    ),
                )
        }

        test("parses BOOL columns") {
            parse("CREATE TABLE flags (active BOOL);").single() shouldBe
                Statement.Create("flags", listOf(Statement.Column("active", ColumnType.BOOL)))
        }

        test("parses INSERT with a column list and multiple rows") {
            parse("INSERT INTO users (id, name) VALUES (1, 'alice'), (2, 'bob');").single() shouldBe
                Statement.Insert(
                    "users",
                    listOf("id", "name"),
                    listOf(
                        listOf(Expression.Literal(Value.Int(1)), Expression.Literal(Value.Text("alice"))),
                        listOf(Expression.Literal(Value.Int(2)), Expression.Literal(Value.Text("bob"))),
                    ),
                )
        }

        test("parses TRUE, FALSE and NULL literals") {
            parse("INSERT INTO t VALUES (TRUE, FALSE, NULL);").single() shouldBe
                Statement.Insert(
                    "t",
                    null,
                    listOf(
                        listOf(
                            Expression.Literal(Value.Bool(true)),
                            Expression.Literal(Value.Bool(false)),
                            Expression.Literal(Value.Null),
                        ),
                    ),
                )
        }

        test("parses SELECT with star projection and WHERE") {
            val statement = parse("SELECT * FROM users WHERE id > 1;").single()

            statement shouldBe
                Statement.Select(
                    projection = listOf(Statement.Item.Star),
                    from = Statement.TableRef("users"),
                    where =
                        Expression.Binary(
                            Expression.Column("id"),
                            Expression.Operator.GT,
                            Expression.Literal(Value.Int(1)),
                        ),
                )
        }

        test("parses SELECT projections with aliases") {
            val statement = parse("SELECT id + 1 AS next FROM users;").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection shouldBe
                listOf(
                    Statement.Item.Expr(
                        Expression.Binary(Expression.Column("id"), Expression.Operator.PLUS, Expression.Literal(Value.Int(1))),
                        "next",
                    ),
                )
        }

        test("parses joins with table aliases and qualified columns") {
            val statement =
                parse("SELECT u.id FROM users AS u INNER JOIN orders o ON u.id = o.user_id;")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            statement.from shouldBe Statement.TableRef("users", "u")
            statement.joins shouldBe
                listOf(
                    Statement.Join(
                        Statement.TableRef("orders", "o"),
                        Expression.Binary(
                            Expression.Column("id", "u"),
                            Expression.Operator.EQ,
                            Expression.Column("user_id", "o"),
                        ),
                    ),
                )
        }

        test("parses GROUP BY, ORDER BY and LIMIT") {
            val statement =
                parse("SELECT id, COUNT(*) AS n FROM t GROUP BY id ORDER BY n DESC, id LIMIT 5;")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            statement.groupBy shouldBe listOf(Expression.Column("id"))
            statement.orderBy shouldBe
                listOf(
                    Statement.OrderItem(Expression.Column("n"), descending = true),
                    Statement.OrderItem(Expression.Column("id")),
                )
            statement.limit shouldBe 5
        }

        test("parses aggregate calls") {
            val statement =
                parse("SELECT COUNT(*), SUM(id) FROM t;").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection shouldBe
                listOf(
                    Statement.Item.Expr(Expression.Function("COUNT", emptyList(), star = true), null),
                    Statement.Item.Expr(Expression.Function("SUM", listOf(Expression.Column("id"))), null),
                )
        }

        test("parses UPDATE with several assignments and WHERE") {
            parse("UPDATE t SET a = 1, b = a + 1 WHERE id = 2;").single() shouldBe
                Statement.Update(
                    "t",
                    listOf(
                        Statement.Assignment("a", Expression.Literal(Value.Int(1))),
                        Statement.Assignment(
                            "b",
                            Expression.Binary(Expression.Column("a"), Expression.Operator.PLUS, Expression.Literal(Value.Int(1))),
                        ),
                    ),
                    Expression.Binary(Expression.Column("id"), Expression.Operator.EQ, Expression.Literal(Value.Int(2))),
                )
        }

        test("parses DELETE without WHERE and DROP statements") {
            parse("DELETE FROM t; DROP TABLE t; DROP INDEX i;").size shouldBe 3
        }

        test("parses CREATE INDEX") {
            parse("CREATE INDEX idx ON t (a, b);").single() shouldBe
                Statement.CreateIndex("idx", "t", listOf("a", "b"))
        }

        test("parses transaction statements") {
            parse("BEGIN; COMMIT; ROLLBACK;") shouldBe
                listOf(Statement.Begin, Statement.Commit, Statement.Rollback)
        }

        test("binds AND tighter than OR and NOT tighter than both") {
            val statement =
                parse("SELECT * FROM t WHERE NOT a = 1 AND b = 2 OR c = 3;")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            statement.where?.accept(Expression.Printer()) shouldBe "((NOT (a = 1) AND (b = 2)) OR (c = 3))"
        }

        test("parses multiple statements separated by semicolons") {
            parse("CREATE TABLE t (id INT); INSERT INTO t VALUES (1); SELECT * FROM t;").size shouldBe 3
        }

        test("requires a semicolon between statements") {
            val error = shouldThrow<SqlException> { parse("SELECT * FROM a SELECT * FROM b") }

            error.message shouldBe "Expected ';' after statement, found 'SELECT' (at position 16)"
        }

        test("fails on an unknown statement") {
            val error = shouldThrow<SqlException> { parse("ALTER TABLE t;") }

            error.message shouldBe "Expected a statement, found 'ALTER' (at position 0)"
        }

        test("fails on a missing column type") {
            val error = shouldThrow<SqlException> { parse("CREATE TABLE t (id);") }

            error.message shouldBe "Expected INT, TEXT or BOOL, found ')' (at position 18)"
        }

        test("fails on an unbalanced parenthesis") {
            val error = shouldThrow<SqlException> { parse("SELECT (1 FROM t;") }

            error.message shouldBe "Expected ')' after expression, found 'FROM' (at position 10)"
        }
    })
