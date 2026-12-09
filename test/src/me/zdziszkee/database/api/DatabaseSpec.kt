package me.zdziszkee.database.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.SqlException

private fun QueryResult.rows(): List<List<Value>> {
    val result = shouldBeInstanceOf<QueryResult.Rows>()
    return result.rows
        .asSequence()
        .map { it.values }
        .toList()
}

private fun QueryResult.columns(): List<String> = shouldBeInstanceOf<QueryResult.Rows>().columns

class DatabaseSpec :
    FunSpec({
        test("creates a table, inserts rows and selects them back") {
            val db = Database()

            db.execute("CREATE TABLE users (id INT, name TEXT);").single() shouldBe
                QueryResult.Command("Table 'users' created")
            db.execute("INSERT INTO users VALUES (1, 'alice'), (2, 'bob');").single() shouldBe
                QueryResult.Command("2 row(s) inserted")

            val result = db.execute("SELECT * FROM users;").single()
            result.columns() shouldBe listOf("id", "name")
            result.rows() shouldBe
                listOf(
                    listOf(Value.IntValue(1), Value.TextValue("alice")),
                    listOf(Value.IntValue(2), Value.TextValue("bob")),
                )
        }

        test("filters rows with WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT);")
            db.execute("INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');")

            val result = db.execute("SELECT name FROM t WHERE id > 1 AND name <> 'c';").single()

            result.columns() shouldBe listOf("name")
            result.rows() shouldBe listOf(listOf(Value.TextValue("b")))
        }

        test("supports OR and NOT in WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")
            db.execute("INSERT INTO t VALUES (1), (2), (3);")

            db.execute("SELECT id FROM t WHERE id = 1 OR id = 3;").single().rows() shouldBe
                listOf(listOf(Value.IntValue(1)), listOf(Value.IntValue(3)))
            db.execute("SELECT id FROM t WHERE NOT id = 2;").single().rows() shouldBe
                listOf(listOf(Value.IntValue(1)), listOf(Value.IntValue(3)))
        }

        test("inserts with an explicit column list, defaulting the rest to NULL") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT);")
            db.execute("INSERT INTO t (name) VALUES ('zoe');")

            db.execute("SELECT * FROM t;").single().rows() shouldBe
                listOf(listOf(Value.NullValue, Value.TextValue("zoe")))
        }

        test("projects expressions with aliases") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")
            db.execute("INSERT INTO t VALUES (1);")

            val result = db.execute("SELECT id + 10 AS next_id FROM t;").single()

            result.columns() shouldBe listOf("next_id")
            result.rows() shouldBe listOf(listOf(Value.IntValue(11)))
        }

        test("executes multiple statements in one call") {
            val db = Database()

            val results =
                db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (7); SELECT * FROM t;")

            results.size shouldBe 3
            results[0] shouldBe QueryResult.Command("Table 't' created")
            results[1] shouldBe QueryResult.Command("1 row(s) inserted")
            results[2].rows() shouldBe listOf(listOf(Value.IntValue(7)))
        }

        test("rejects a duplicate table") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            val error = shouldThrow<SqlException> { db.execute("CREATE TABLE t (id INT);") }

            error.message shouldBe "Table already exists: t"
        }

        test("rejects an unknown table") {
            val error = shouldThrow<SqlException> { Database().execute("SELECT * FROM missing;") }

            error.message shouldBe "Unknown table: missing"
        }

        test("rejects a value of the wrong type") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            val error = shouldThrow<SqlException> { db.execute("INSERT INTO t VALUES ('oops');") }

            error.message shouldBe "Column 'id' expects INT, got oops"
        }

        test("rejects the wrong number of values") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT);")

            val error = shouldThrow<SqlException> { db.execute("INSERT INTO t VALUES (1);") }

            error.message shouldBe "Expected 2 values, got 1"
        }

        test("rejects an unknown column in an insert column list") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            val error = shouldThrow<SqlException> { db.execute("INSERT INTO t (missing) VALUES (1);") }

            error.message shouldBe "Unknown column: missing"
        }

        test("rejects a non-boolean WHERE expression") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")
            db.execute("INSERT INTO t VALUES (1);")

            val error = shouldThrow<SqlException> { db.execute("SELECT * FROM t WHERE id;").single().rows() }

            error.message shouldBe "Operator 'WHERE' requires a boolean, got 1"
        }

        test("compares text values") {
            val db = Database()
            db.execute("CREATE TABLE t (name TEXT);")
            db.execute("INSERT INTO t VALUES ('anna'), ('bob');")

            db.execute("SELECT name FROM t WHERE name < 'bob';").single().rows() shouldBe
                listOf(listOf(Value.TextValue("anna")))
        }
    })
