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
import me.zdziszkee.database.data.Value
import me.zdziszkee.database.sql.SqlException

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
    })
