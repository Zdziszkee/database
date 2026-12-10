package me.zdziszkee.database.frontend

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.zdziszkee.database.frontend.ast.Expression
import me.zdziszkee.database.frontend.ast.Statement
import me.zdziszkee.database.sql
import me.zdziszkee.database.storage.Value

private fun parse(name: String) = Parser(Lexer(sql("parser/$name.sql")).tokenize()).parseStatements()

class ParserSpec :
    FunSpec({
        test("parses CREATE TABLE with multiple columns") {
            parse("parses-create-table-with-multiple-columns").single() shouldBe
                Statement.Create(
                    "users",
                    listOf(
                        Statement.Column("id", ColumnType.INT),
                        Statement.Column("name", ColumnType.TEXT),
                    ),
                )
        }

        test("parses BOOL columns") {
            parse("parses-bool-columns").single() shouldBe
                Statement.Create("flags", listOf(Statement.Column("active", ColumnType.BOOL)))
        }

        test("parses INSERT with a column list and multiple rows") {
            parse("parses-insert-with-a-column-list-and-multiple-rows").single() shouldBe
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
            parse("parses-true-false-and-null-literals").single() shouldBe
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
            val statement = parse("parses-select-with-star-projection-and-where").single()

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
            val statement =
                parse("parses-select-projections-with-aliases").single().shouldBeInstanceOf<Statement.Select>()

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
                parse("parses-joins-with-table-aliases-and-qualified-columns")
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
                parse("parses-group-by-order-by-and-limit")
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
            val statement = parse("parses-aggregate-calls").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection shouldBe
                listOf(
                    Statement.Item.Expr(Expression.Function("COUNT", emptyList(), star = true), null),
                    Statement.Item.Expr(Expression.Function("SUM", listOf(Expression.Column("id"))), null),
                )
        }

        test("parses UPDATE with several assignments and WHERE") {
            parse("parses-update-with-several-assignments-and-where").single() shouldBe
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
            parse("parses-delete-without-where-and-drop-statements").size shouldBe 3
        }

        test("parses CREATE INDEX") {
            parse("parses-create-index").single() shouldBe
                Statement.CreateIndex("idx", "t", listOf("a", "b"))
        }

        test("parses transaction statements") {
            parse("parses-transaction-statements") shouldBe
                listOf(Statement.Begin, Statement.Commit, Statement.Rollback)
        }

        test("binds AND tighter than OR and NOT tighter than both") {
            val statement =
                parse("binds-and-tighter-than-or-and-not-tighter-than-both")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            statement.where?.accept(Expression.Printer()) shouldBe "((NOT (a = 1) AND (b = 2)) OR (c = 3))"
        }

        test("parses multiple statements separated by semicolons") {
            parse("parses-multiple-statements-separated-by-semicolons").size shouldBe 3
        }

        test("requires a semicolon between statements") {
            val error = shouldThrow<SqlException> { parse("requires-a-semicolon-between-statements") }

            error.message shouldBe "Expected ';' after statement, found 'SELECT' (at position 16)"
        }

        test("fails on an unknown statement") {
            val error = shouldThrow<SqlException> { parse("fails-on-an-unknown-statement") }

            error.message shouldBe "Expected a statement, found 'ALTER' (at position 0)"
        }

        test("fails on a missing column type") {
            val error = shouldThrow<SqlException> { parse("fails-on-a-missing-column-type") }

            error.message shouldBe "Expected INT, TEXT or BOOL, found ')' (at position 18)"
        }

        test("fails on an unbalanced parenthesis") {
            val error = shouldThrow<SqlException> { parse("fails-on-an-unbalanced-parenthesis") }

            error.message shouldBe "Expected ')' after expression, found 'FROM' (at position 10)"
        }
    })
