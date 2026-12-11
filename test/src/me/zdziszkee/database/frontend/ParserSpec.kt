package me.zdziszkee.database.frontend

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.zdziszkee.database.frontend.syntax.Expression
import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.sql
import me.zdziszkee.database.storage.Value

private fun parse(name: String) = Parser(Lexer(sql("parser/$name.sql")).tokenize()).parse()

class ParserSpec :
    FunSpec({
        test("parses CREATE TABLE with multiple columns") {
            parse("parses-create-table-with-multiple-columns").single() shouldBe
                Statement.Create(
                    "users",
                    listOf(
                        Statement.Column("id", Type.INTEGER),
                        Statement.Column("name", Type.TEXT),
                    ),
                )
        }

        test("parses boolean columns") {
            parse("parses-boolean-columns").single() shouldBe
                Statement.Create("flags", listOf(Statement.Column("active", Type.BOOLEAN)))
        }

        test("parses INSERT with a column list and multiple rows") {
            parse("parses-insert-with-a-column-list-and-multiple-rows").single() shouldBe
                Statement.Insert(
                    "users",
                    listOf("id", "name"),
                    listOf(
                        listOf(Expression.Literal(Value.Integer(1)), Expression.Literal(Value.Text("alice"))),
                        listOf(Expression.Literal(Value.Integer(2)), Expression.Literal(Value.Text("bob"))),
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
                            Expression.Literal(Value.Boolean(true)),
                            Expression.Literal(Value.Boolean(false)),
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
                    from = Statement.TableReference("users"),
                    where =
                        Expression.Binary(
                            Expression.Column("id"),
                            Expression.Operator.GREATER_THAN,
                            Expression.Literal(Value.Integer(1)),
                        ),
                )
        }

        test("parses SELECT projections with aliases") {
            val statement =
                parse("parses-select-projections-with-aliases").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection shouldBe
                listOf(
                    Statement.Item.Expression(
                        Expression.Binary(Expression.Column("id"), Expression.Operator.PLUS, Expression.Literal(Value.Integer(1))),
                        "next",
                    ),
                )
        }

        test("parses joins with table aliases and qualified columns") {
            val [_, from, joins] =
                parse("parses-joins-with-table-aliases-and-qualified-columns")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            from shouldBe Statement.TableReference("users", "u")
            joins shouldBe
                listOf(
                    Statement.Join(
                        Statement.TableReference("orders", "o"),
                        Expression.Binary(
                            Expression.Column("id", "u"),
                            Expression.Operator.EQUAL,
                            Expression.Column("user_id", "o"),
                        ),
                    ),
                )
        }

        test("parses GROUP BY, ORDER BY and LIMIT") {
            val [_, _, _, _, groupBy, orderBy, limit] =
                parse("parses-group-by-order-by-and-limit")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            groupBy shouldBe listOf(Expression.Column("id"))
            orderBy shouldBe
                listOf(
                    Statement.OrderItem(Expression.Column("n"), descending = true),
                    Statement.OrderItem(Expression.Column("id")),
                )
            limit shouldBe 5
        }

        test("parses aggregate calls") {
            val statement = parse("parses-aggregate-calls").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection shouldBe
                listOf(
                    Statement.Item.Expression(Expression.Function("COUNT", emptyList(), star = true), null),
                    Statement.Item.Expression(Expression.Function("SUM", listOf(Expression.Column("id"))), null),
                )
        }

        test("parses UPDATE with several assignments and WHERE") {
            parse("parses-update-with-several-assignments-and-where").single() shouldBe
                Statement.Update(
                    "t",
                    listOf(
                        Statement.Assignment("a", Expression.Literal(Value.Integer(1))),
                        Statement.Assignment(
                            "b",
                            Expression.Binary(Expression.Column("a"), Expression.Operator.PLUS, Expression.Literal(Value.Integer(1))),
                        ),
                    ),
                    Expression.Binary(Expression.Column("id"), Expression.Operator.EQUAL, Expression.Literal(Value.Integer(2))),
                )
        }

        test("parses DELETE without WHERE and DROP statements") {
            parse("parses-delete-without-where-and-drop-statements").size shouldBe 3
        }

        test("parses CREATE INDEX") {
            parse("parses-create-index").single() shouldBe
                Statement.CreateIndex("idx", "t", listOf("a", "b"))
        }

        test("parses CREATE UNIQUE INDEX") {
            parse("parses-create-unique-index").single() shouldBe
                Statement.CreateIndex("idx", "t", listOf("a", "b"), unique = true)
        }

        test("parses CREATE INDEX with column directions") {
            parse("parses-create-index-with-column-directions").single() shouldBe
                Statement.CreateIndex("idx", "t", listOf("a", "b", "c"))
        }

        test("parses DROP IF EXISTS statements") {
            parse("parses-drop-if-exists-statements") shouldBe
                listOf(
                    Statement.DropTable("t", ifExists = true),
                    Statement.DropIndex("i", ifExists = true),
                    Statement.DropView("v", ifExists = true),
                )
        }

        test("parses SELECT without FROM") {
            val statement = parse("parses-select-without-from").single().shouldBeInstanceOf<Statement.Select>()

            statement.from shouldBe null
            statement.joins shouldBe emptyList()
            statement.projection.size shouldBe 1
        }

        test("parses an empty IN list") {
            val statement = parse("parses-empty-in-list").single().shouldBeInstanceOf<Statement.Select>()

            statement.where shouldBe Expression.In(Expression.Column("id"), emptyList(), null, negated = false)
        }

        test("parses REINDEX statements") {
            parse("parses-reindex") shouldBe
                listOf(Statement.Reindex("idx"), Statement.Reindex("t"), Statement.Reindex())
        }

        test("parses REPLACE and INSERT OR REPLACE") {
            val replaceFlags =
                parse("parses-replace-and-insert-or-replace")
                    .filterIsInstance<Statement.Insert>()
                    .map { it.replace }

            replaceFlags shouldBe listOf(true, true, false)
        }

        test("parses CREATE TRIGGER and DROP TRIGGER") {
            val statements = parse("parses-create-and-drop-trigger")
            val create = statements.first().shouldBeInstanceOf<Statement.CreateTrigger>()

            create.name shouldBe "trg"
            create.timing shouldBe Statement.TriggerTiming.AFTER
            create.event shouldBe Statement.TriggerEvent.INSERT
            create.table shouldBe "t"
            create.columns shouldBe null
            (create.condition != null) shouldBe true
            create.body.size shouldBe 2
            statements[1] shouldBe Statement.DropTrigger("trg")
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
            val error = shouldThrow<Failure> { parse("requires-a-semicolon-between-statements") }

            error.message shouldBe "Expected ';' after statement, found 'SELECT' (at position 16)"
        }

        test("fails on an unknown statement") {
            val error = shouldThrow<Failure> { parse("fails-on-an-unknown-statement") }

            error.message shouldBe "Expected a statement, found 'GRANT' (at position 0)"
        }

        test("fails on a missing column type") {
            val error = shouldThrow<Failure> { parse("fails-on-a-missing-column-type") }

            error.message shouldBe "Expected INT, TEXT or BOOL, found ')' (at position 18)"
        }

        test("fails on an unbalanced parenthesis") {
            val error = shouldThrow<Failure> { parse("fails-on-an-unbalanced-parenthesis") }

            error.message shouldBe "Expected ')' after expression, found 'FROM' (at position 10)"
        }

        test("parses DISTINCT and HAVING") {
            val [_, _, _, _, groupBy, _, _, distinct, having] =
                parse("parses-distinct-and-having").single().shouldBeInstanceOf<Statement.Select>()

            distinct shouldBe true
            groupBy shouldBe listOf(Expression.Column("dept"))
            having shouldBe
                Expression.Binary(
                    Expression.Function("COUNT", emptyList(), star = true),
                    Expression.Operator.GREATER_THAN,
                    Expression.Literal(Value.Integer(1)),
                )
        }

        test("parses set operations") {
            val [_, operations] = parse("parses-set-operations").single().shouldBeInstanceOf<Statement.Compound>()

            operations.map { it.operator } shouldBe
                listOf(Statement.SetOperation.UNION, Statement.SetOperation.INTERSECT, Statement.SetOperation.EXCEPT)
            operations.map { it.all } shouldBe listOf(true, false, false)
        }

        test("parses outer joins") {
            val statement = parse("parses-outer-joins").single().shouldBeInstanceOf<Statement.Select>()

            statement.joins.map { it.type } shouldBe
                listOf(Statement.JoinType.LEFT, Statement.JoinType.RIGHT, Statement.JoinType.FULL)
        }

        test("parses comma joins") {
            val statement = parse("parses-comma-joins").single().shouldBeInstanceOf<Statement.Select>()

            statement.joins.map { it.type } shouldBe listOf(Statement.JoinType.CROSS, Statement.JoinType.INNER)
            statement.joins.map { it.comma } shouldBe listOf(true, false)
        }

        test("parses CROSS, NATURAL and USING joins") {
            parse("parses-cross-natural-and-using-joins").size shouldBe 3
        }

        test("parses a subquery in FROM") {
            val statement = parse("parses-a-subquery-in-from").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection.size shouldBe 1
        }

        test("parses IS NULL, IN, BETWEEN and LIKE predicates") {
            val statement =
                parse("parses-is-null-in-between-and-like-predicates")
                    .single()
                    .shouldBeInstanceOf<Statement.Select>()

            (statement.where != null) shouldBe true
        }

        test("parses CASE and CAST expressions") {
            val statement =
                parse("parses-case-and-cast-expressions").single().shouldBeInstanceOf<Statement.Select>()

            statement.projection.size shouldBe 4
        }

        test("parses ANY, ALL and SOME comparisons") {
            val statement =
                parse("parses-any-all-and-some-comparisons").single().shouldBeInstanceOf<Statement.Select>()

            (statement.where != null) shouldBe true
        }

        test("parses CREATE TABLE with constraints and types") {
            val [name, columns, _] =
                parse("parses-create-table-with-constraints-and-types")
                    .single()
                    .shouldBeInstanceOf<Statement.Create>()

            name shouldBe "t"
            columns.map { it.name } shouldBe
                listOf("id", "code", "amount", "active", "d", "start_time", "ts", "nickname")
            columns.first().type shouldBe Type.INTEGER
        }

        test("parses CREATE VIEW and ALTER TABLE") {
            parse("parses-create-view-and-alter-table").size shouldBe 8
        }

        test("parses savepoint statements") {
            val statements = parse("parses-savepoint-statements")

            statements.size shouldBe 6
            statements.first() shouldBe Statement.Begin
            statements.last() shouldBe Statement.Commit
        }

        test("parses INSERT ... SELECT") {
            val [table, columns] = parse("parses-insert-select").single().shouldBeInstanceOf<Statement.Insert>()

            table shouldBe "dst"
            columns shouldBe listOf("a", "b")
        }
    })
