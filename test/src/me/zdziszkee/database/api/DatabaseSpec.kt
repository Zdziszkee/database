package me.zdziszkee.database.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.prometheus.metrics.model.snapshots.CounterSnapshot
import io.prometheus.metrics.model.snapshots.GaugeSnapshot
import io.prometheus.metrics.model.snapshots.HistogramSnapshot
import io.prometheus.metrics.model.snapshots.MetricSnapshots
import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.storage.Value
import java.nio.file.Files

private fun Query.rows(): List<List<Value>> =
    shouldBeInstanceOf<Rows>()
        .asSequence()
        .map { it.values }
        .toList()

private fun Query.columns(): List<String> = shouldBeInstanceOf<Rows>().columns

private fun MetricSnapshots.counter(name: String): Double =
    filterIsInstance<CounterSnapshot>()
        .first { it.metadata.name == name }
        .dataPoints
        .sumOf { it.value }

private fun MetricSnapshots.counterOperations(name: String): List<String> =
    filterIsInstance<CounterSnapshot>()
        .first { it.metadata.name == name }
        .dataPoints
        .map { requireNotNull(it.labels.get("operation")) { "missing operation label" } }

private fun MetricSnapshots.counterStatuses(name: String): List<String> =
    filterIsInstance<CounterSnapshot>()
        .first { it.metadata.name == name }
        .dataPoints
        .map { requireNotNull(it.labels.get("status")) { "missing status label" } }

private fun MetricSnapshots.histogramCount(name: String): Long =
    filterIsInstance<HistogramSnapshot>()
        .first { it.metadata.name == name }
        .dataPoints
        .sumOf { it.count }

private fun MetricSnapshots.gauge(name: String): Double =
    filterIsInstance<GaugeSnapshot>()
        .first { it.metadata.name == name }
        .dataPoints
        .sumOf { it.value }

class DatabaseSpec :
    FunSpec({
        test("creates a table, inserts rows and selects them back") {
            val db = Database()

            db.execute("CREATE TABLE users (id INT, name TEXT);").single() shouldBe
                Command("Table 'users' created")
            db.execute("INSERT INTO users VALUES (1, 'alice'), (2, 'bob');").single() shouldBe
                Command("2 row(s) inserted")

            val result = db.execute("SELECT * FROM users;").single()
            result.columns() shouldBe listOf("id", "name")
            result.rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("alice")),
                    listOf(Value.Int(2), Value.Text("bob")),
                )
        }

        test("filters rows with WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT);")
            db.execute("INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');")

            val result = db.execute("SELECT name FROM t WHERE id > 1 AND name <> 'c';").single()

            result.columns() shouldBe listOf("name")
            result.rows() shouldBe listOf(listOf(Value.Text("b")))
        }

        test("supports OR and NOT in WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")
            db.execute("INSERT INTO t VALUES (1), (2), (3);")

            db.execute("SELECT id FROM t WHERE id = 1 OR id = 3;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
            db.execute("SELECT id FROM t WHERE NOT id = 2;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
        }

        test("inserts with an explicit column list, defaulting the rest to NULL") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT);")
            db.execute("INSERT INTO t (name) VALUES ('zoe');")

            db.execute("SELECT * FROM t;").single().rows() shouldBe
                listOf(listOf(Value.Null, Value.Text("zoe")))
        }

        test("projects expressions with aliases") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")
            db.execute("INSERT INTO t VALUES (1);")

            val result = db.execute("SELECT id + 10 AS next_id FROM t;").single()

            result.columns() shouldBe listOf("next_id")
            result.rows() shouldBe listOf(listOf(Value.Int(11)))
        }

        test("executes multiple statements in one call") {
            val db = Database()

            val results =
                db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (7); SELECT * FROM t;")

            results.size shouldBe 3
            results[0] shouldBe Command("Table 't' created")
            results[1] shouldBe Command("1 row(s) inserted")
            results[2].rows() shouldBe listOf(listOf(Value.Int(7)))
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
                listOf(listOf(Value.Text("anna")))
        }

        test("counts executed statements and consumed rows") {
            val db = Database()

            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2);")
            val result = db.execute("SELECT * FROM t;").single().shouldBeInstanceOf<Rows>()
            result.asSequence().toList()

            val metrics = db.scrape()
            metrics.counter("db_statements_executed") shouldBe 3.0
            metrics.counter("db_rows_returned") shouldBe 2.0
        }

        test("labels statement counters by operation kind") {
            val db = Database()

            val results = db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1); SELECT * FROM t;")
            results.filterIsInstance<Rows>().forEach { it.asSequence().toList() }

            db.scrape().counterOperations("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("create_table", "insert", "select")
        }

        test("records statement duration as a histogram") {
            val db = Database()

            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1);")

            db.scrape().histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts failed statements with an error status") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            shouldThrow<SqlException> { db.execute("SELECT * FROM missing;") }

            val metrics = db.scrape()
            metrics.counter("db_statements_executed") shouldBe 2.0
            metrics.counterStatuses("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("success", "error")
            metrics.histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts parse errors without recording a statement") {
            val db = Database()

            shouldThrow<SqlException> { db.execute("SELEC * FROM t;") }

            val metrics = db.scrape()
            metrics.counter("db_parse_errors") shouldBe 1.0
            metrics.counter("db_statements_executed") shouldBe 0.0
        }

        test("labels returned rows by operation") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1);")

            db.execute("SELECT * FROM t;").single().rows()

            db.scrape().counterOperations("db_rows_returned") shouldContainExactlyInAnyOrder
                listOf("select")
        }

        test("counts inserted rows and ignores rejected inserts") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (3);")

            shouldThrow<SqlException> { db.execute("INSERT INTO t VALUES ('oops');") }

            db.scrape().counter("db_rows_inserted") shouldBe 3.0
        }

        test("exposes the catalog size as a gauge") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); CREATE TABLE u (id INT);")

            db.scrape().gauge("db_tables") shouldBe 2.0
        }

        test("stores and filters BOOL values") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, active BOOL);")
            db.execute("INSERT INTO t VALUES (1, TRUE), (2, FALSE), (3, NULL);")

            db.execute("SELECT id FROM t WHERE active;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute("SELECT id FROM t WHERE NOT active;").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
        }

        test("rejects a value of the wrong type for a BOOL column") {
            val db = Database()
            db.execute("CREATE TABLE t (active BOOL);")

            val error = shouldThrow<SqlException> { db.execute("INSERT INTO t VALUES ('yes');") }

            error.message shouldBe "Column 'active' expects BOOL, got yes"
        }

        test("updates rows with and without WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (1, 'a'), (2, 'b');")

            db.execute("UPDATE t SET name = 'x' WHERE id = 2;").single() shouldBe Command("1 row(s) updated")
            db.execute("UPDATE t SET name = 'y';").single() shouldBe Command("2 row(s) updated")

            db.execute("SELECT * FROM t ORDER BY id;").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("y")),
                    listOf(Value.Int(2), Value.Text("y")),
                )
        }

        test("rejects updates to unknown columns and wrong types") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1);")

            shouldThrow<SqlException> { db.execute("UPDATE t SET missing = 1;") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute("UPDATE t SET id = 'x';") }.message shouldBe
                "Column 'id' expects INT, got x"
        }

        test("deletes rows with and without WHERE") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (3);")

            db.execute("DELETE FROM t WHERE id > 1;").single() shouldBe Command("2 row(s) deleted")
            db.execute("DELETE FROM t;").single() shouldBe Command("1 row(s) deleted")

            db.execute("SELECT * FROM t;").single().rows() shouldBe emptyList()
        }

        test("drops tables") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            db.execute("DROP TABLE t;").single() shouldBe Command("Table 't' dropped")
            shouldThrow<SqlException> { db.execute("SELECT * FROM t;") }.message shouldBe "Unknown table: t"
            shouldThrow<SqlException> { db.execute("DROP TABLE t;") }.message shouldBe "Unknown table: t"
        }

        test("orders rows, resolves aliases and limits the result") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (2, 'b'), (1, 'c'), (3, 'a');")

            db.execute("SELECT id FROM t ORDER BY id;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(3)))
            db.execute("SELECT id FROM t ORDER BY id DESC;").single().rows() shouldBe
                listOf(listOf(Value.Int(3)), listOf(Value.Int(2)), listOf(Value.Int(1)))
            db.execute("SELECT id + 10 AS n FROM t ORDER BY n DESC LIMIT 2;").single().rows() shouldBe
                listOf(listOf(Value.Int(13)), listOf(Value.Int(12)))
            db.execute("SELECT id FROM t ORDER BY name, id DESC;").single().rows() shouldBe
                listOf(listOf(Value.Int(3)), listOf(Value.Int(2)), listOf(Value.Int(1)))
        }

        test("sorts NULLs last ascending and first descending") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (2), (NULL), (1);")

            db.execute("SELECT id FROM t ORDER BY id;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Null))
            db.execute("SELECT id FROM t ORDER BY id DESC;").single().rows() shouldBe
                listOf(listOf(Value.Null), listOf(Value.Int(2)), listOf(Value.Int(1)))
        }

        test("computes aggregates over all rows") {
            val db = Database()
            db.execute("CREATE TABLE t (v INT); INSERT INTO t VALUES (1), (2), (NULL), (3);")

            val result = db.execute("SELECT COUNT(*), COUNT(v), SUM(v), MIN(v), MAX(v) FROM t;").single()

            result.rows() shouldBe
                listOf(
                    listOf(
                        Value.Int(4),
                        Value.Int(3),
                        Value.Int(6),
                        Value.Int(1),
                        Value.Int(3),
                    ),
                )
        }

        test("returns one aggregate row over empty input") {
            val db = Database()
            db.execute("CREATE TABLE t (v INT);")

            db.execute("SELECT COUNT(*), SUM(v) FROM t;").single().rows() shouldBe
                listOf(listOf(Value.Int(0), Value.Null))
        }

        test("groups rows and orders grouped output") {
            val db = Database()
            db.execute("CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 1), ('b', 2), ('a', 3);")

            db.execute("SELECT k, COUNT(*) AS n, SUM(v) FROM t GROUP BY k ORDER BY n DESC;").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Int(2), Value.Int(4)),
                    listOf(Value.Text("b"), Value.Int(1), Value.Int(2)),
                )
        }

        test("rejects ungrouped columns and unknown aggregates") {
            val db = Database()
            db.execute("CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 1);")

            shouldThrow<SqlException> { db.execute("SELECT k, COUNT(*) FROM t;") }.message shouldBe
                "Column 'k' must appear in GROUP BY or be used in an aggregate function"
            shouldThrow<SqlException> { db.execute("SELECT MEDIAN(v) FROM t;").single().rows() }.message shouldBe
                "Unknown function: MEDIAN"
            shouldThrow<SqlException> { db.execute("SELECT SUM(COUNT(v)) FROM t;") }.message shouldBe
                "Nested aggregate functions are not allowed"
        }

        test("joins tables with aliases and qualified columns") {
            val db = Database()
            db.execute(
                "CREATE TABLE users (id INT, name TEXT);" +
                    "CREATE TABLE orders (id INT, user_id INT, total INT);" +
                    "INSERT INTO users VALUES (1, 'ann'), (2, 'bob');" +
                    "INSERT INTO orders VALUES (10, 1, 5), (11, 1, 7), (12, 2, 3);",
            )

            val joined =
                db.execute(
                    "SELECT u.name, o.total FROM users u INNER JOIN orders o ON u.id = o.user_id ORDER BY o.total;",
                )
            joined.single().rows() shouldBe
                listOf(
                    listOf(Value.Text("bob"), Value.Int(3)),
                    listOf(Value.Text("ann"), Value.Int(5)),
                    listOf(Value.Text("ann"), Value.Int(7)),
                )
            db
                .execute("SELECT * FROM users u JOIN orders o ON u.id = o.user_id LIMIT 1;")
                .single()
                .columns() shouldBe
                listOf("id", "name", "id", "user_id", "total")
        }

        test("rejects ambiguous and unknown join columns") {
            val db = Database()
            db.execute("CREATE TABLE a (id INT); CREATE TABLE b (id INT); INSERT INTO a VALUES (1); INSERT INTO b VALUES (1);")

            shouldThrow<SqlException> { db.execute("SELECT id FROM a JOIN b ON a.id = b.id;").single().rows() }
                .message shouldBe "Ambiguous column: id"
            shouldThrow<SqlException> { db.execute("SELECT * FROM a JOIN b ON a.missing = b.id;").single().rows() }
                .message shouldBe "Unknown column: a.missing"
        }

        test("uses an index without changing results and maintains it on writes") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT); INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c');")
            db.execute("CREATE INDEX idx ON t (id);")

            db.execute("SELECT name FROM t WHERE id = 2;").single().rows() shouldBe
                listOf(listOf(Value.Text("b")))

            db.execute("UPDATE t SET name = 'z' WHERE id = 2; DELETE FROM t WHERE id = 1;")
            db.execute("SELECT name FROM t WHERE id = 2;").single().rows() shouldBe
                listOf(listOf(Value.Text("z")))
            db.execute("SELECT id FROM t ORDER BY id;").single().rows() shouldBe
                listOf(listOf(Value.Int(2)), listOf(Value.Int(3)))
        }

        test("validates index definitions") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); CREATE INDEX idx ON t (id);")

            shouldThrow<SqlException> { db.execute("CREATE INDEX idx ON t (id);") }.message shouldBe
                "Index already exists: idx"
            shouldThrow<SqlException> { db.execute("CREATE INDEX other ON t (missing);") }.message shouldBe
                "Unknown column: missing"
            db.execute("DROP INDEX idx;").single() shouldBe Command("Index 'idx' dropped")
            shouldThrow<SqlException> { db.execute("DROP INDEX idx;") }.message shouldBe "Unknown index: idx"
        }

        test("rolls back and commits transactions") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            db.execute("BEGIN; INSERT INTO t VALUES (1); ROLLBACK;")
            db.execute("SELECT * FROM t;").single().rows() shouldBe emptyList()

            db.execute("BEGIN; INSERT INTO t VALUES (2); COMMIT;")
            db.execute("SELECT * FROM t;").single().rows() shouldBe listOf(listOf(Value.Int(2)))
        }

        test("rolls back DDL and nested transaction state") {
            val db = Database()
            db.execute("BEGIN; CREATE TABLE t (id INT); INSERT INTO t VALUES (1); ROLLBACK;")

            shouldThrow<SqlException> { db.execute("SELECT * FROM t;") }.message shouldBe "Unknown table: t"
        }

        test("rejects nested BEGIN and COMMIT without a transaction") {
            val db = Database()

            shouldThrow<SqlException> { db.execute("COMMIT;") }.message shouldBe "No transaction in progress"
            db.execute("BEGIN;")
            shouldThrow<SqlException> { db.execute("BEGIN;") }.message shouldBe "Transaction already in progress"
            db.execute("ROLLBACK;")
        }

        test("propagates NULL through comparisons and boolean operators") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2), (NULL);")

            db.execute("SELECT id FROM t WHERE id = NULL;").single().rows() shouldBe emptyList()
            db.execute("SELECT id FROM t WHERE id <> 1;").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
            db.execute("SELECT id FROM t WHERE id = 1 OR id = NULL;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute("SELECT id FROM t WHERE NOT id = NULL;").single().rows() shouldBe emptyList()
        }

        test("keeps select results stable when the table changes afterwards") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1), (2);")

            val result = db.execute("SELECT * FROM t;").single()
            db.execute("DELETE FROM t WHERE id = 1; INSERT INTO t VALUES (3);")

            result.rows() shouldBe listOf(listOf(Value.Int(1)), listOf(Value.Int(2)))
        }

        test("rejects unknown columns before any row is evaluated") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); INSERT INTO t VALUES (1);")

            shouldThrow<SqlException> { db.execute("SELECT missing FROM t;") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute("SELECT missing FROM t LIMIT 0;") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute("UPDATE t SET id = missing WHERE FALSE;") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute("SELECT COUNT() FROM t GROUP BY id;") }.message shouldBe
                "Aggregate COUNT expects one argument"
        }

        test("does not keep earlier rows when a multi-row INSERT fails") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT);")

            shouldThrow<SqlException> { db.execute("INSERT INTO t VALUES (1), ('x');") }

            db.execute("SELECT * FROM t;").single().rows() shouldBe emptyList()
        }

        test("matches GROUP BY columns case-insensitively and by expression") {
            val db = Database()
            db.execute("CREATE TABLE t (a INT); INSERT INTO t VALUES (1);")

            db.execute("SELECT A FROM t GROUP BY a;").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute("SELECT a + 1 FROM t GROUP BY a + 1;").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
        }

        test("supports aggregates in grouped ORDER BY and rejects ungrouped columns") {
            val db = Database()
            db.execute("CREATE TABLE t (k TEXT, v INT); INSERT INTO t VALUES ('a', 5), ('a', 1), ('b', 2);")

            db.execute("SELECT k, COUNT(*) FROM t GROUP BY k ORDER BY COUNT(*) DESC;").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Int(2)),
                    listOf(Value.Text("b"), Value.Int(1)),
                )
            shouldThrow<SqlException> {
                db.execute("SELECT k, COUNT(*) FROM t GROUP BY k ORDER BY v DESC;").single().rows()
            }.message shouldBe "Column 'v' must appear in GROUP BY or be used in an aggregate function"
        }

        test("rejects join modifiers it does not implement") {
            val db = Database()
            db.execute("CREATE TABLE a (x INT); CREATE TABLE b (y INT);")

            shouldThrow<SqlException> { db.execute("SELECT * FROM a LEFT JOIN b ON x = y;") }.message shouldBe
                "Only INNER JOIN is supported, found 'LEFT' (at position 16)"
        }

        test("rejects duplicate INSERT columns and integer overflow") {
            val db = Database()
            db.execute("CREATE TABLE t (a INT);")

            shouldThrow<SqlException> { db.execute("INSERT INTO t (a, a) VALUES (1, 2);") }.message shouldBe
                "Duplicate column: a"
            db.execute("INSERT INTO t VALUES (2147483647);")
            shouldThrow<SqlException> { db.execute("SELECT a + 1 FROM t;").single().rows() }.message shouldBe
                "Integer overflow in '+'"
        }

        test("rejects unknown functions and aggregate misuse outside grouped selects") {
            val db = Database()
            db.execute("CREATE TABLE t (id INT); CREATE TABLE u (id INT);")

            shouldThrow<SqlException> { db.execute("SELECT * FROM t JOIN u ON FOO(t.id) = u.id;") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute("SELECT COUNT(*) FROM t GROUP BY FOO(id);") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute("UPDATE t SET id = FOO(1) WHERE FALSE;") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute("DELETE FROM t WHERE FOO(id);") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute("UPDATE t SET id = COUNT(*) WHERE FALSE;") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
            shouldThrow<SqlException> { db.execute("DELETE FROM t WHERE COUNT(*) > 0;") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
        }

        test("refuses to save uncommitted transaction state") {
            val file = Files.createTempDirectory("subq").resolve("data.sql")
            val db = Database()
            db.execute("CREATE TABLE t (id INT); BEGIN; INSERT INTO t VALUES (1);")

            shouldThrow<IllegalStateException> { db.saveTo(file) }

            db.execute("ROLLBACK;")
            db.saveTo(file)
        }

        test("round-trips tables, indexes and values through a SQL dump") {
            val file = Files.createTempDirectory("subq").resolve("data.sql")
            val db = Database()
            db.execute("CREATE TABLE t (id INT, name TEXT, active BOOL);")
            db.execute("INSERT INTO t VALUES (1, 'it''s', TRUE), (2, NULL, FALSE);")
            db.execute("CREATE INDEX idx ON t (id);")
            db.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)

            loaded.execute("SELECT * FROM t ORDER BY id;").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("it's"), Value.Bool(true)),
                    listOf(Value.Int(2), Value.Null, Value.Bool(false)),
                )
            loaded.execute("SELECT name FROM t WHERE id = 1;").single().rows() shouldBe
                listOf(listOf(Value.Text("it's")))
        }

        test("treats a missing dump file as an empty database") {
            val missing = Files.createTempDirectory("subq").resolve("missing.sql")

            Database().loadFrom(missing)
        }
    })
