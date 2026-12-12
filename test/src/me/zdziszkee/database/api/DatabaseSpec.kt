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
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import me.zdziszkee.database.Script
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.load
import me.zdziszkee.database.sql
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal
import kotlin.io.path.createTempDirectory

private fun Database.execute(
    script: Script,
    section: String,
): List<Query> = execute(script[section])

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
            val script = load("database/creates-a-table-inserts-rows-and-selects-them-back.sql")
            val database = Database()

            database.execute(script, "create").single() shouldBe
                Command("Table 'users' created")
            database.execute(script, "insert").single() shouldBe
                Command("2 row(s) inserted")

            val result = database.execute(script, "select").single()
            result.columns() shouldBe listOf("id", "name")
            result.rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("alice")),
                    listOf(Value.Integer(2), Value.Text("bob")),
                )
        }

        test("filters rows with WHERE") {
            val script = load("database/filters-rows-with-where.sql")
            val database = Database()
            database.execute(script, "setup")

            val result = database.execute(script, "filtered").single()

            result.columns() shouldBe listOf("name")
            result.rows() shouldBe listOf(listOf(Value.Text("b")))
        }

        test("supports OR and NOT in WHERE") {
            val script = load("database/supports-or-and-not-in-where.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "disjunction").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
            database.execute(script, "negation").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
        }

        test("inserts with an explicit column list, defaulting the rest to NULL") {
            val script = load("database/inserts-with-an-explicit-column-list-defaulting-the-rest-to-null.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "insert")

            database.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Null, Value.Text("zoe")))
        }

        test("projects expressions with aliases") {
            val script = load("database/projects-expressions-with-aliases.sql")
            val database = Database()
            database.execute(script, "setup")

            val result = database.execute(script, "select").single()

            result.columns() shouldBe listOf("next_id")
            result.rows() shouldBe listOf(listOf(Value.Integer(11)))

            val bare = database.execute(script, "bare-alias").single()
            bare.columns() shouldBe listOf("next_id", "negated")
            bare.rows() shouldBe listOf(listOf(Value.Integer(11), Value.Integer(-1)))
        }

        test("executes multiple statements in one call") {
            val database = Database()

            val results = database.execute(sql("database/executes-multiple-statements-in-one-call.sql"))

            results.size shouldBe 3
            results[0] shouldBe Command("Table 't' created")
            results[1] shouldBe Command("1 row(s) inserted")
            results[2].rows() shouldBe listOf(listOf(Value.Integer(7)))
        }

        test("rejects a duplicate table") {
            val script = load("database/rejects-a-duplicate-table.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "duplicate") }

            error.message shouldBe "Table already exists: t"
        }

        test("rejects an unknown table") {
            val error = shouldThrow<Failure> { Database().execute(sql("database/rejects-an-unknown-table.sql")) }

            error.message shouldBe "Unknown table: missing"
        }

        test("rejects a value of the wrong type") {
            val script = load("database/rejects-a-value-of-the-wrong-type.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "invalid") }

            error.message shouldBe "Column 'id' expects INT, got oops"
        }

        test("rejects the wrong number of values") {
            val script = load("database/rejects-the-wrong-number-of-values.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "invalid") }

            error.message shouldBe "Expected 2 values, got 1"
        }

        test("rejects an unknown column in an insert column list") {
            val script = load("database/rejects-an-unknown-column-in-an-insert-column-list.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "invalid") }

            error.message shouldBe "Unknown column: missing"
        }

        test("rejects a non-boolean WHERE expression") {
            val script = load("database/rejects-a-non-boolean-where-expression.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "invalid").single().rows() }

            error.message shouldBe "Operator 'WHERE' requires a boolean, got 1"
        }

        test("compares text values") {
            val script = load("database/compares-text-values.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "filtered").single().rows() shouldBe
                listOf(listOf(Value.Text("anna")))
        }

        test("counts executed statements and consumed rows") {
            val script = load("database/counts-executed-statements-and-consumed-rows.sql")
            val database = Database()

            database.execute(script, "setup")
            val result = database.execute(script, "select").single().shouldBeInstanceOf<Rows>()
            result.asSequence().toList()

            val metrics = database.scrape()
            metrics.counter("db_statements_executed") shouldBe 3.0
            metrics.counter("db_rows_returned") shouldBe 2.0
        }

        test("labels statement counters by operation kind") {
            val database = Database()

            val results = database.execute(sql("database/labels-statement-counters-by-operation-kind.sql"))
            results.filterIsInstance<Rows>().forEach { it.asSequence().toList() }

            database.scrape().counterOperations("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("create_table", "insert", "select")
        }

        test("records statement duration as a histogram") {
            val database = Database()

            database.execute(sql("database/records-statement-duration-as-a-histogram.sql"))

            database.scrape().histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts failed statements with an error status") {
            val script = load("database/counts-failed-statements-with-an-error-status.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "failing") }

            val metrics = database.scrape()
            metrics.counter("db_statements_executed") shouldBe 2.0
            metrics.counterStatuses("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("success", "error")
            metrics.histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts parse errors without recording a statement") {
            val database = Database()

            shouldThrow<Failure> { database.execute(sql("database/counts-parse-errors-without-recording-a-statement.sql")) }

            val metrics = database.scrape()
            metrics.counter("db_parse_errors") shouldBe 1.0
            metrics.counter("db_statements_executed") shouldBe 0.0
        }

        test("labels returned rows by operation") {
            val script = load("database/labels-returned-rows-by-operation.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "select").single().rows()

            database.scrape().counterOperations("db_rows_returned") shouldContainExactlyInAnyOrder
                listOf("select")
        }

        test("counts inserted rows and ignores rejected inserts") {
            val script = load("database/counts-inserted-rows-and-ignores-rejected-inserts.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "rejected") }

            database.scrape().counter("db_rows_inserted") shouldBe 3.0
        }

        test("exposes the catalog size as a gauge") {
            val database = Database()
            database.execute(sql("database/exposes-the-catalog-size-as-a-gauge.sql"))

            database.scrape().gauge("db_tables") shouldBe 2.0
        }

        test("counts affected rows by operation") {
            val script = load("database/counts-affected-rows-by-operation.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "update")
            database.execute(script, "delete")

            val metrics = database.scrape()
            metrics.counter("db_rows_affected") shouldBe 6.0
            metrics.counterOperations("db_rows_affected") shouldContainExactlyInAnyOrder
                listOf("insert", "update", "delete")
        }

        test("stores and filters boolean values") {
            val script = load("database/stores-and-filters-boolean-values.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "active").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)))
            database.execute(script, "inactive").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)))
        }

        test("rejects a value of the wrong type for a boolean column") {
            val script = load("database/rejects-a-value-of-the-wrong-type-for-a-boolean-column.sql")
            val database = Database()
            database.execute(script, "setup")

            val error = shouldThrow<Failure> { database.execute(script, "invalid") }

            error.message shouldBe "Column 'active' expects BOOL, got yes"
        }

        test("updates rows with and without WHERE") {
            val script = load("database/updates-rows-with-and-without-where.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "update-by-id").single() shouldBe Command("1 row(s) updated")
            database.execute(script, "update-all").single() shouldBe Command("2 row(s) updated")

            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("y")),
                    listOf(Value.Integer(2), Value.Text("y")),
                )
        }

        test("rejects updates to unknown columns and wrong types") {
            val script = load("database/rejects-updates-to-unknown-columns-and-wrong-types.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "wrong-type") }.message shouldBe
                "Column 'id' expects INT, got x"
        }

        test("deletes rows with and without WHERE") {
            val script = load("database/deletes-rows-with-and-without-where.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "delete-some").single() shouldBe Command("2 row(s) deleted")
            database.execute(script, "delete-rest").single() shouldBe Command("1 row(s) deleted")

            database.execute(script, "select").single().rows() shouldBe emptyList()
        }

        test("drops tables") {
            val script = load("database/drops-tables.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "drop").single() shouldBe Command("Table 't' dropped")
            shouldThrow<Failure> { database.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
            shouldThrow<Failure> { database.execute(script, "drop-again") }.message shouldBe "Unknown table: t"
        }

        test("drops objects only if they exist") {
            val script = load("database/drops-objects-if-they-exist.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "missing-table").single() shouldBe Command("Table 'missing' does not exist")
            database.execute(script, "missing-index").single() shouldBe Command("Index 'missing' does not exist")
            database.execute(script, "missing-view").single() shouldBe Command("View 'missing' does not exist")
            database.execute(script, "existing-view").single() shouldBe Command("View 'v' dropped")
            database.execute(script, "existing-index").single() shouldBe Command("Index 'idx' dropped")
            database.execute(script, "existing-table").single() shouldBe Command("Table 't' dropped")
            database.execute(script, "existing-table").single() shouldBe Command("Table 't' does not exist")
        }

        test("evaluates expressions without FROM") {
            val script = load("database/evaluates-expressions-without-from.sql")
            val database = Database()

            database.execute(script, "arithmetic").single().rows() shouldBe
                listOf(listOf(Value.Integer(2), Value.Integer(6)))
            database.execute(script, "in-list").single().rows() shouldBe
                listOf(listOf(Value.Boolean(false), Value.Boolean(true)))
            database.execute(script, "scalar-function").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("A"), Value.Integer(3)))
            database.execute(script, "where-true").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "where-false").single().rows() shouldBe emptyList()
        }

        test("computes aggregates without FROM") {
            val script = load("database/computes-aggregates-without-from.sql")
            val database = Database()

            database.execute(script, "aggregates").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Integer(1),
                        Value.Integer(1),
                        Value.Integer(2),
                        Value.Integer(3),
                        Value.Integer(4),
                    ),
                )
            database.execute(script, "filtered-aggregate").single().rows() shouldBe
                listOf(listOf(Value.Integer(0), Value.Null))
            database.execute(script, "grouped").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "having-false").single().rows() shouldBe emptyList()
        }

        test("evaluates FROM-less selects in compounds and subqueries") {
            val script = load("database/evaluates-fromless-selects-in-compounds-and-subqueries.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "union-all").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)))
            database.execute(script, "scalar-subquery").single().rows() shouldBe listOf(listOf(Value.Integer(5)))
            database.execute(script, "exists").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "correlated").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)))
        }

        test("rejects column references without FROM") {
            val script = load("database/rejects-column-references-without-from.sql")
            val database = Database()

            shouldThrow<Failure> { database.execute(script, "unknown-in-projection").single().rows() }
                .message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-in-where").single().rows() }
                .message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-qualified").single().rows() }
                .message shouldBe "Unknown column: t.missing"
            shouldThrow<Failure> { database.execute(script, "unknown-in-group-by").single().rows() }
                .message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-in-order-by").single().rows() }
                .message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-with-limit-zero").single().rows() }
                .message shouldBe "Unknown column: missing"
        }

        test("rejects SELECT star without FROM") {
            val script = load("database/rejects-star-without-from.sql")
            val database = Database()

            shouldThrow<Failure> { database.execute(script, "star").single().rows() }
                .message shouldBe "Cannot use * without FROM"
            shouldThrow<Failure> { database.execute(script, "star-with-expression").single().rows() }
                .message shouldBe "Cannot use * without FROM"
        }

        test("inserts rows with INSERT SELECT without FROM") {
            val script = load("database/inserts-rows-with-insert-select-without-from.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "insert").single() shouldBe Command("1 row(s) inserted")
            database.execute(script, "insert-filtered-out").single() shouldBe Command("0 row(s) inserted")
            database.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("x")))
        }

        test("round-trips a view without FROM through a dump") {
            val script = load("database/round-trips-a-view-without-from-through-a-dump.sql")
            val file = createTempDirectory("database").resolve("data.sql")
            val database = Database()
            database.execute(script, "create")
            database.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)

            loaded.execute(script["select"]).single().rows() shouldBe listOf(listOf(Value.Integer(2)))
        }

        test("filters rows with empty IN lists") {
            val script = load("database/filters-rows-with-empty-in-lists.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "in-empty").single().rows() shouldBe emptyList()
            database.execute(script, "not-in-empty").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "null-in-empty").single().rows() shouldBe
                listOf(
                    listOf(Value.Boolean(false), Value.Boolean(true)),
                    listOf(Value.Boolean(false), Value.Boolean(true)),
                    listOf(Value.Boolean(false), Value.Boolean(true)),
                )
        }

        test("reindexes an index and keeps lookups correct") {
            val script = load("database/reindexes-an-index.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "reindex-index").single() shouldBe Command("'idx' reindexed")
            database.execute(script, "lookup").single().rows() shouldBe listOf(listOf(Value.Text("b")))
            database.execute(script, "reindex-table").single() shouldBe Command("'t' reindexed")
            database.execute(script, "lookup").single().rows() shouldBe listOf(listOf(Value.Text("b")))
            database.execute(script, "reindex-all").single() shouldBe Command("All indexes reindexed")
            database.execute(script, "lookup").single().rows() shouldBe listOf(listOf(Value.Text("b")))
            shouldThrow<Failure> { database.execute(script, "unknown-index") }
                .message shouldBe "Unknown index: missing"
        }

        test("replaces rows on primary key conflict") {
            val script = load("database/replaces-rows-on-primary-key-conflict.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "replace").single() shouldBe Command("1 row(s) inserted")
            database.execute(script, "select-after-replace").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("b")))
            database.execute(script, "insert-or-replace").single() shouldBe Command("2 row(s) inserted")
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("d")),
                    listOf(Value.Integer(2), Value.Text("c")),
                )
        }

        test("replaces rows on unique conflict") {
            val script = load("database/replaces-rows-on-unique-conflict.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "multi-conflict").single() shouldBe Command("1 row(s) inserted")
            database.execute(script, "select-after-multi-conflict").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("y")))
            database.execute(script, "intra-batch").single() shouldBe Command("2 row(s) inserted")
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("y")),
                    listOf(Value.Integer(3), Value.Text("w")),
                )
        }

        test("rejects a replace that violates a constraint and keeps the original rows") {
            val script = load("database/rejects-a-replace-that-violates-a-constraint.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "check") }.message shouldBe "CHECK constraint violated"
            shouldThrow<Failure> { database.execute(script, "not-null") }
                .message shouldBe "Column 'name' must not be NULL"
            shouldThrow<Failure> { database.execute(script, "foreign-key-child") }
                .message shouldBe "Foreign key violation: parent = 99"
            shouldThrow<Failure> { database.execute(script, "foreign-key-parent") }
                .message shouldBe "Foreign key violation: t.id = 1 is referenced by c.t_id"
            shouldThrow<Failure> { database.execute(script, "atomic-batch") }
                .message shouldBe "CHECK constraint violated"
            database.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("x"), Value.Text("a"), Value.Integer(1)))
        }

        test("evaluates blob literals") {
            val script = load("database/evaluates-blob-literals.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "literal").single().rows() shouldBe
                listOf(listOf(Value.Blob("012".toByteArray(Charsets.ISO_8859_1))))
            database.execute(script, "cast-to-text").single().rows() shouldBe listOf(listOf(Value.Text("012")))
            database.execute(script, "in-list").single().rows() shouldBe
                listOf(listOf(Value.Boolean(false), Value.Boolean(true)))
            database.execute(script, "equals-blob").single().rows() shouldBe
                listOf(listOf(Value.Boolean(true), Value.Boolean(false)))
        }

        test("creates, fires and drops triggers") {
            val script = load("database/creates-and-drops-triggers.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "create").single() shouldBe Command("Trigger 'copy_insert' created")
            shouldThrow<Failure> { database.execute(script, "duplicate") }
                .message shouldBe "Trigger already exists: copy_insert"
            database.execute(script, "insert")
            database.execute(script, "audit").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "drop").single() shouldBe Command("Trigger 'copy_insert' dropped")
            database.execute(script, "insert-after-drop")
            database.execute(script, "audit-after-drop").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            shouldThrow<Failure> { database.execute(script, "drop-again") }
                .message shouldBe "Unknown trigger: copy_insert"
        }

        test("fires BEFORE and AFTER triggers only when WHEN is true") {
            val script = load("database/fires-before-and-after-triggers-with-when.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "insert-below-threshold")
            database.execute(script, "audit").single().rows() shouldBe emptyList()
            database.execute(script, "insert-above-threshold")
            database.execute(script, "audit").single().rows() shouldBe
                listOf(listOf(Value.Text("before")), listOf(Value.Text("after")))
        }

        test("fires UPDATE OF and DELETE triggers with OLD and NEW values") {
            val script = load("database/fires-update-and-delete-triggers.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "update-name")
            database.execute(script, "audit").single().rows() shouldBe listOf(listOf(Value.Text("a->b")))
            database.execute(script, "update-other-column")
            database.execute(script, "audit").single().rows() shouldBe listOf(listOf(Value.Text("a->b")))
            database.execute(script, "delete")
            database.execute(script, "audit").single().rows() shouldBe
                listOf(listOf(Value.Text("a->b")), listOf(Value.Text("b")))
        }

        test("rejects invalid trigger definitions") {
            val script = load("database/rejects-invalid-trigger-definitions.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "unknown-table") }
                .message shouldBe "Unknown table: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-update-column") }
                .message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-when-column") }
                .message shouldBe "Unknown column: NEW.missing"
        }

        test("rolls back the statement when a trigger body fails") {
            val script = load("database/rolls-back-when-a-trigger-body-fails.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "insert") }
                .message shouldBe "Column 'id' expects INT, got x"
            database.execute(script, "select-t").single().rows() shouldBe emptyList()
            database.execute(script, "select-audit").single().rows() shouldBe emptyList()
        }

        test("round-trips a trigger through a dump") {
            val script = load("database/round-trips-a-trigger-through-a-dump.sql")
            val file = createTempDirectory("database").resolve("data.sql")
            val database = Database()
            database.execute(script, "setup")
            database.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)
            loaded.execute(script, "insert")
            loaded.execute(script, "audit").single().rows() shouldBe listOf(listOf(Value.Integer(7)))
        }

        test("stores and filters REAL and FLOAT values") {
            val script = load("database/stores-and-filters-real-values.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Real(1.5), Value.Real(2.0)),
                    listOf(Value.Integer(2), Value.Real(2.25), Value.Real(3.5)),
                    listOf(Value.Integer(3), Value.Real(3.0), Value.Real(4.25)),
                )
            database.execute(script, "arithmetic").single().rows() shouldBe
                listOf(listOf(Value.Real(2.5), Value.Real(3.0)))
            database.execute(script, "filtered").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "aggregates").single().rows() shouldBe
                listOf(listOf(Value.Real(6.75), Value.Real(2.25)))
            database.execute(script, "casts").single().rows() shouldBe
                listOf(listOf(Value.Real(1.0), Value.Real(2.5), Value.Real(2.5)))
        }

        test("creates a unique index and rejects duplicate values") {
            val script = load("database/creates-and-rejects-unique-indexes.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "create-over-duplicates") }
                .message shouldBe "Duplicate value for UNIQUE column 'v': 1"
            database.execute(script, "create").single() shouldBe Command("Index 'idx_t' created")
            shouldThrow<Failure> { database.execute(script, "insert-duplicate") }
                .message shouldBe "Duplicate value for UNIQUE column 'code': x"
            database.execute(script, "insert-nulls").single() shouldBe Command("2 row(s) inserted")
            shouldThrow<Failure> { database.execute(script, "update-to-duplicate") }
                .message shouldBe "Duplicate value for UNIQUE column 'code': y"
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("x")),
                    listOf(Value.Integer(2), Value.Text("y")),
                    listOf(Value.Integer(3), Value.Null),
                    listOf(Value.Integer(4), Value.Null),
                )
        }

        test("selects from a parenthesized join") {
            val script = load("database/selects-from-a-parenthesized-join.sql")
            val database = Database()
            database.execute(script, "setup")

            val cross =
                listOf(
                    listOf(Value.Integer(1), Value.Text("p")),
                    listOf(Value.Integer(1), Value.Text("q")),
                    listOf(Value.Integer(2), Value.Text("p")),
                    listOf(Value.Integer(2), Value.Text("q")),
                )
            database.execute(script, "parenthesized").single().rows() shouldBe cross
            database.execute(script, "parenthesized-comma").single().rows() shouldBe cross
            database.execute(script, "aliased-group").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1)),
                    listOf(Value.Integer(1)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(2)),
                )
        }

        test("allows star with GROUP BY when all columns are grouped") {
            val script = load("database/allows-star-with-group-by-when-all-columns-grouped.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Integer(10)),
                    listOf(Value.Integer(1), Value.Integer(20)),
                    listOf(Value.Integer(2), Value.Integer(30)),
                )
        }

        test("evaluates common table expressions") {
            val script = load("database/evaluates-common-table-expressions.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "simple").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "chained").single().rows() shouldBe listOf(listOf(Value.Integer(3)))
            database.execute(script, "columns").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "shadow").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "in-subquery").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
            shouldThrow<Failure> { database.execute(script, "recursive").single().rows() }
                .message shouldBe "Recursive CTEs are not supported, found 'x' (at position 15)"
            database.execute(script, "simple").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
        }

        test("takes bare columns from the single MIN or MAX row") {
            val script = load("database/takes-bare-columns-from-the-min-max-row.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "single-min").single().rows() shouldBe
                listOf(listOf(Value.Text("a"), Value.Integer(1), Value.Integer(1)))
            database.execute(script, "single-max").single().rows() shouldBe
                listOf(listOf(Value.Text("a"), Value.Integer(5), Value.Integer(5)))
            database.execute(script, "min-and-max").single().rows() shouldBe
                listOf(listOf(Value.Text("a"), Value.Integer(5), Value.Integer(1), Value.Integer(5)))
            database.execute(script, "grouped-bare").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Integer(5), Value.Integer(2)),
                    listOf(Value.Text("b"), Value.Integer(2), Value.Integer(1)),
                )
            database.execute(script, "order-by-aggregate").single().rows() shouldBe
                listOf(listOf(Value.Text("a"), Value.Integer(5)))
        }

        test("rejects dropping a referenced table or column") {
            val script = load("database/rejects-dropping-a-referenced-table.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "drop-table") }
                .message shouldBe "Cannot drop table 'parent': referenced by child"
            shouldThrow<Failure> { database.execute(script, "drop-column") }
                .message shouldBe "Cannot drop column 'id': referenced by child"
            database.execute(script, "drop-child-first")
        }

        test("orders rows, resolves aliases and limits the result") {
            val script = load("database/orders-rows-resolves-aliases-and-limits-the-result.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "ascending").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "descending").single().rows() shouldBe
                listOf(listOf(Value.Integer(3)), listOf(Value.Integer(2)), listOf(Value.Integer(1)))
            database.execute(script, "alias-and-limit").single().rows() shouldBe
                listOf(listOf(Value.Integer(13)), listOf(Value.Integer(12)))
            database.execute(script, "two-keys").single().rows() shouldBe
                listOf(listOf(Value.Integer(3)), listOf(Value.Integer(2)), listOf(Value.Integer(1)))
            database.execute(script, "ordinal").single().rows() shouldBe
                listOf(listOf(Value.Integer(13)), listOf(Value.Integer(12)), listOf(Value.Integer(11)))
            shouldThrow<Failure> {
                database.execute(script, "ordinal-out-of-range").single().rows()
            }.message shouldBe "ORDER BY position 5 is not in select list"
            database.execute(script, "offset").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
            database.execute(script, "offset-only").single().rows() shouldBe listOf(listOf(Value.Integer(3)))
        }

        test("sorts NULLs first ascending and last descending by default") {
            val script = load("database/sorts-nulls-first-ascending-and-last-descending.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "ascending").single().rows() shouldBe
                listOf(listOf(Value.Null), listOf(Value.Integer(1)), listOf(Value.Integer(2)))
            database.execute(script, "descending").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(1)), listOf(Value.Null))
            database.execute(script, "nulls-first-ascending").single().rows() shouldBe
                listOf(listOf(Value.Null), listOf(Value.Integer(1)), listOf(Value.Integer(2)))
            database.execute(script, "nulls-last-descending").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(1)), listOf(Value.Null))
        }

        test("computes aggregates over all rows") {
            val script = load("database/computes-aggregates-over-all-rows.sql")
            val database = Database()
            database.execute(script, "setup")

            val result = database.execute(script, "aggregates").single()

            result.rows() shouldBe
                listOf(
                    listOf(
                        Value.Integer(4),
                        Value.Integer(3),
                        Value.Integer(6),
                        Value.Integer(1),
                        Value.Integer(3),
                    ),
                )
        }

        test("returns one aggregate row over empty input") {
            val script = load("database/returns-one-aggregate-row-over-empty-input.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "aggregates").single().rows() shouldBe
                listOf(listOf(Value.Integer(0), Value.Null))
        }

        test("groups rows and orders grouped output") {
            val script = load("database/groups-rows-and-orders-grouped-output.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "grouped").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Integer(2), Value.Integer(4)),
                    listOf(Value.Text("b"), Value.Integer(1), Value.Integer(2)),
                )
        }

        test("allows ungrouped columns and rejects unknown aggregates") {
            val script = load("database/allows-ungrouped-columns-and-rejects-unknown-aggregates.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "ungrouped-column").single().rows() shouldBe
                listOf(listOf(Value.Text("a"), Value.Integer(1)))
            shouldThrow<Failure> { database.execute(script, "unknown-aggregate").single().rows() }.message shouldBe
                "Unknown function: MEDIAN"
            shouldThrow<Failure> { database.execute(script, "nested-aggregate") }.message shouldBe
                "Nested aggregate functions are not allowed"
        }

        test("joins tables with aliases and qualified columns") {
            val script = load("database/joins-tables-with-aliases-and-qualified-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            val joined = database.execute(script, "joined")
            joined.single().rows() shouldBe
                listOf(
                    listOf(Value.Text("bob"), Value.Integer(3)),
                    listOf(Value.Text("ann"), Value.Integer(5)),
                    listOf(Value.Text("ann"), Value.Integer(7)),
                )
            database.execute(script, "star").single().columns() shouldBe
                listOf("id", "name", "id", "user_id", "total")
        }

        test("rejects ambiguous and unknown join columns") {
            val script = load("database/rejects-ambiguous-and-unknown-join-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "ambiguous").single().rows() }
                .message shouldBe "Ambiguous column: id"
            shouldThrow<Failure> { database.execute(script, "unknown").single().rows() }
                .message shouldBe "Unknown column: a.missing"
        }

        test("uses an index without changing results and maintains it on writes") {
            val script = load("database/uses-an-index-without-changing-results-and-maintains-it-on-writes.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "index")

            database.execute(script, "lookup").single().rows() shouldBe
                listOf(listOf(Value.Text("b")))

            database.execute(script, "mutate")
            database.execute(script, "lookup-after-update").single().rows() shouldBe
                listOf(listOf(Value.Text("z")))
            database.execute(script, "all-rows").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
        }

        test("validates index definitions") {
            val script = load("database/validates-index-definitions.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "duplicate") }.message shouldBe
                "Index already exists: idx"
            shouldThrow<Failure> { database.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            database.execute(script, "drop").single() shouldBe Command("Index 'idx' dropped")
            shouldThrow<Failure> { database.execute(script, "drop-again") }.message shouldBe "Unknown index: idx"
        }

        test("rolls back and commits transactions") {
            val script = load("database/rolls-back-and-commits-transactions.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "rolled-back")
            database.execute(script, "empty").single().rows() shouldBe emptyList()

            database.execute(script, "committed")
            database.execute(script, "one-row").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
        }

        test("rolls back schema changes and nested transaction state") {
            val script = load("database/rolls-back-schema-changes-and-nested-transaction-state.sql")
            val database = Database()
            database.execute(script, "rollback-schema-changes")

            shouldThrow<Failure> { database.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
        }

        test("rejects nested BEGIN and COMMIT without a transaction") {
            val script = load("database/rejects-nested-begin-and-commit-without-a-transaction.sql")
            val database = Database()

            shouldThrow<Failure> { database.execute(script, "commit-without-transaction") }.message shouldBe
                "No transaction in progress"
            database.execute(script, "begin")
            shouldThrow<Failure> { database.execute(script, "nested-begin") }.message shouldBe
                "Transaction already in progress"
            database.execute(script, "rollback")
        }

        test("propagates NULL through comparisons and boolean operators") {
            val script = load("database/propagates-null-through-comparisons-and-boolean-operators.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "equals-null").single().rows() shouldBe emptyList()
            database.execute(script, "not-equals-one").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)))
            database.execute(script, "or-null").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)))
            database.execute(script, "not-equals-null").single().rows() shouldBe emptyList()
        }

        test("keeps select results stable when the table changes afterwards") {
            val script = load("database/keeps-select-results-stable-when-the-table-changes-afterwards.sql")
            val database = Database()
            database.execute(script, "setup")

            val result = database.execute(script, "select").single()
            database.execute(script, "mutate")

            result.rows() shouldBe listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)))
        }

        test("rejects unknown columns before any row is evaluated") {
            val script = load("database/rejects-unknown-columns-before-any-row-is-evaluated.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "unknown-in-select") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-with-limit-zero") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "count-without-argument") }.message shouldBe
                "Aggregate COUNT expects one argument"
        }

        test("does not keep earlier rows when a multi-row INSERT fails") {
            val script = load("database/does-not-keep-earlier-rows-when-a-multi-row-insert-fails.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "invalid") }

            database.execute(script, "select").single().rows() shouldBe emptyList()
        }

        test("matches GROUP BY columns case-insensitively and by expression") {
            val script = load("database/matches-group-by-columns-case-insensitively-and-by-expression.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "by-column").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)))
            database.execute(script, "by-expression").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)))
        }

        test("supports aggregates in grouped ORDER BY and allows ungrouped columns") {
            val script = load("database/supports-aggregates-in-grouped-order-by-and-allows-ungrouped-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "ordered").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Integer(2)),
                    listOf(Value.Text("b"), Value.Integer(1)),
                )
            database.execute(script, "bare-order").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Integer(2)),
                    listOf(Value.Text("b"), Value.Integer(1)),
                )
        }

        test("left joins tables and keeps unmatched rows") {
            val script = load("database/left-joins-tables-and-keeps-unmatched-rows.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "left-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Integer(5)),
                    listOf(Value.Text("ann"), Value.Integer(7)),
                    listOf(Value.Text("bob"), Value.Null),
                    listOf(Value.Text("cid"), Value.Null),
                )
            database.execute(script, "left-outer-join").single().rows() shouldBe
                listOf(listOf(Value.Text("bob")), listOf(Value.Text("cid")))
        }

        test("rejects duplicate INSERT columns and integer overflow") {
            val script = load("database/rejects-duplicate-insert-columns-and-integer-overflow.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "duplicate-column") }.message shouldBe
                "Duplicate column: a"
            database.execute(script, "maximum-integer")
            shouldThrow<Failure> { database.execute(script, "overflow").single().rows() }.message shouldBe
                "Integer overflow in '+'"
        }

        test("rejects unknown functions and aggregate misuse outside grouped selects") {
            val script = load("database/rejects-unknown-functions-and-aggregate-misuse-outside-grouped-selects.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "unknown-in-join") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { database.execute(script, "unknown-in-group-by") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { database.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { database.execute(script, "unknown-in-delete") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { database.execute(script, "aggregate-in-update") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
            shouldThrow<Failure> { database.execute(script, "aggregate-in-delete") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
        }

        test("refuses to save uncommitted transaction state") {
            val script = load("database/refuses-to-save-uncommitted-transaction-state.sql")
            val file = createTempDirectory("database").resolve("data.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<IllegalStateException> { database.saveTo(file) }

            database.execute(script, "rollback")
            database.saveTo(file)
        }

        test("round-trips tables, indexes and values through a SQL dump") {
            val script = load("database/round-trips-tables-indexes-and-values-through-a-sql-dump.sql")
            val file = createTempDirectory("database").resolve("data.sql")
            val database = Database()
            database.execute(script, "create")
            database.execute(script, "insert")
            database.execute(script, "index")
            database.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)

            loaded.execute(script["select"]).single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("it's"), Value.Boolean(true)),
                    listOf(Value.Integer(2), Value.Null, Value.Boolean(false)),
                )
            loaded.execute(script["lookup"]).single().rows() shouldBe
                listOf(listOf(Value.Text("it's")))
        }

        test("treats a missing dump file as an empty database") {
            val missing = createTempDirectory("database").resolve("missing.sql")

            Database().loadFrom(missing)
        }

        test("removes duplicate rows with DISTINCT") {
            val script = load("database/removes-duplicate-rows-with-distinct.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "distinct").single().rows() shouldBe
                listOf(listOf(Value.Null), listOf(Value.Text("a")), listOf(Value.Text("b")))
        }

        test("filters groups with HAVING") {
            val script = load("database/filters-groups-with-having.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "having").single().rows() shouldBe listOf(listOf(Value.Text("b"), Value.Integer(3)))
            database.execute(script, "having-sum").single().rows() shouldBe listOf(listOf(Value.Text("b")))
        }

        test("combines result sets with UNION, INTERSECT and EXCEPT") {
            val script = load("database/combines-result-sets-with-union-intersect-and-except.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "union").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)), listOf(Value.Integer(4)))
            database.execute(script, "union-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(
                    listOf(Value.Integer(1)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(2)),
                    listOf(Value.Integer(3)),
                    listOf(Value.Integer(3)),
                    listOf(Value.Integer(4)),
                )
            database.execute(script, "intersect").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "except").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(1)))
            database.execute(script, "intersect-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "except-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)))
            database.execute(script, "intersect-precedence").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)), listOf(Value.Integer(4)))
        }

        test("right joins tables and keeps unmatched rows") {
            val script = load("database/right-joins-tables-and-keeps-unmatched-rows.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "right-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Integer(5)),
                    listOf(Value.Text("ann"), Value.Integer(7)),
                    listOf(Value.Null, Value.Integer(3)),
                )
        }

        test("full joins tables and keeps unmatched rows from both sides") {
            val script = load("database/full-joins-tables-and-keeps-unmatched-rows-from-both-sides.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "full-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Null, Value.Integer(3)),
                    listOf(Value.Integer(1), Value.Null),
                    listOf(Value.Integer(2), Value.Integer(2)),
                )
        }

        test("cross joins tables") {
            val script = load("database/cross-joins-tables.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "cross").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("p")),
                    listOf(Value.Integer(1), Value.Text("q")),
                    listOf(Value.Integer(2), Value.Text("p")),
                    listOf(Value.Integer(2), Value.Text("q")),
                )
        }

        test("comma joins tables") {
            val script = load("database/comma-joins-tables.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "comma").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("p")),
                    listOf(Value.Integer(1), Value.Text("q")),
                    listOf(Value.Integer(2), Value.Text("p")),
                    listOf(Value.Integer(2), Value.Text("q")),
                )
            database.execute(script, "where").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("q"), Value.Integer(20)),
                    listOf(Value.Integer(2), Value.Text("q"), Value.Integer(20)),
                )
            database.execute(script, "derived").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("p")),
                    listOf(Value.Integer(1), Value.Text("q")),
                    listOf(Value.Integer(2), Value.Text("p")),
                    listOf(Value.Integer(2), Value.Text("q")),
                )
        }

        test("binds JOIN tighter than comma in FROM") {
            val script = load("database/comma-joins-tables.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "mixed").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Integer(10), Value.Integer(10)),
                    listOf(Value.Integer(1), Value.Null, Value.Integer(20)),
                    listOf(Value.Integer(2), Value.Integer(10), Value.Integer(10)),
                    listOf(Value.Integer(2), Value.Null, Value.Integer(20)),
                )
        }

        test("rejects ambiguous columns in comma joins") {
            val script = load("database/rejects-ambiguous-comma-join-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "ambiguous").single().rows() }
                .message shouldBe "Ambiguous column: id"
            database.execute(script, "qualified").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Integer(2)))
        }

        test("natural joins tables on their shared columns") {
            val script = load("database/natural-joins-tables-on-their-shared-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "natural").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Text("eng")),
                    listOf(Value.Text("bob"), Value.Text("ops")),
                    listOf(Value.Text("cid"), Value.Text("eng")),
                )
        }

        test("joins tables USING a shared column") {
            val script = load("database/joins-tables-using-a-shared-column.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "using").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Integer(5)),
                    listOf(Value.Text("ann"), Value.Integer(7)),
                )
        }

        test("selects from a derived table in FROM") {
            val script = load("database/selects-from-a-derived-table-in-from.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "derived").single().rows() shouldBe
                listOf(listOf(Value.Text("bob")), listOf(Value.Text("cid")))
        }

        test("evaluates scalar subqueries and returns NULL for an empty scalar subquery") {
            val script = load("database/evaluates-scalar-subqueries-and-returns-null-for-an-empty-scalar-subquery.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "largest").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Integer(7)),
                    listOf(Value.Text("bob"), Value.Integer(7)),
                )
            database.execute(script, "empty-scalar").single().rows() shouldBe
                listOf(listOf(Value.Text("ann"), Value.Null), listOf(Value.Text("bob"), Value.Null))
            database.execute(script, "correlated").single().rows() shouldBe
                listOf(listOf(Value.Text("ann"), Value.Integer(2)), listOf(Value.Text("bob"), Value.Integer(1)))
        }

        test("filters rows with IN lists and NOT IN") {
            val script = load("database/filters-rows-with-in-lists-and-not-in.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "in-list").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
            database.execute(script, "not-in-list").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(4)))
        }

        test("filters rows with IN subqueries and quantified comparisons") {
            val script = load("database/filters-rows-with-in-subqueries-and-quantified-comparisons.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "in-subquery").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            database.execute(script, "any-comparison").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            database.execute(script, "some-comparison").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            database.execute(script, "all-comparison").single().rows() shouldBe
                listOf(listOf(Value.Integer(5)), listOf(Value.Integer(7)))
        }

        test("filters rows with EXISTS subqueries") {
            val script = load("database/filters-rows-with-exists-subqueries.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "exists").single().rows() shouldBe
                listOf(listOf(Value.Text("eng")), listOf(Value.Text("ops")))
            database.execute(script, "not-exists").single().rows() shouldBe listOf(listOf(Value.Text("sales")))
        }

        test("filters rows with IS NULL and IS NOT NULL") {
            val script = load("database/filters-rows-with-is-null-and-is-not-null.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "is-null").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
            database.execute(script, "is-not-null").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
        }

        test("filters rows with BETWEEN and NOT BETWEEN") {
            val script = load("database/filters-rows-with-between-and-not-between.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "between").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "not-between").single().rows() shouldBe
                listOf(listOf(Value.Integer(0)), listOf(Value.Integer(4)))
        }

        test("matches text with LIKE patterns and ESCAPE") {
            val script = load("database/matches-text-with-like-patterns-and-escape.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "prefix").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(2)), listOf(Value.Integer(4)))
            database.execute(script, "underscore").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(4)))
            database.execute(script, "not-like").single().rows() shouldBe
                listOf(listOf(Value.Integer(3)), listOf(Value.Integer(5)), listOf(Value.Integer(6)))
            database.execute(script, "escape").single().rows() shouldBe listOf(listOf(Value.Integer(5)))
        }

        test("projects CASE expressions") {
            val script = load("database/projects-case-expressions.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "searched-case").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("high")),
                    listOf(Value.Integer(2), Value.Text("mid")),
                    listOf(Value.Integer(3), Value.Text("low")),
                )
            database.execute(script, "simple-case").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("top")),
                    listOf(Value.Integer(2), Value.Text("mid")),
                    listOf(Value.Integer(3), Value.Null),
                )
        }

        test("casts values with CAST") {
            val script = load("database/casts-values-with-cast.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "casts").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Integer(42),
                        Value.Text("42"),
                        Value.Decimal(BigDecimal("19.99")),
                        Value.Decimal(BigDecimal("2.50")),
                    ),
                )
        }

        test("evaluates arithmetic, truncated division, decimal literals and concatenation") {
            val script = load("database/evaluates-arithmetic-truncated-division-decimal-literals-and-concatenation.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "multiplication").single().rows() shouldBe
                listOf(listOf(Value.Integer(6)), listOf(Value.Integer(21)))
            database.execute(script, "truncating-division").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
            database.execute(script, "unary-minus").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(-2), Value.Integer(3)),
                    listOf(Value.Integer(-7), Value.Integer(8)),
                )
            database.execute(script, "decimal-arithmetic").single().rows() shouldBe
                listOf(
                    listOf(Value.Decimal(BigDecimal("2.50")), Value.Decimal(BigDecimal("2.50"))),
                    listOf(Value.Decimal(BigDecimal("5.00")), Value.Decimal(BigDecimal("3.75"))),
                )
            database.execute(script, "decimal-division").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("0.63"))), listOf(Value.Decimal(BigDecimal("1.25"))))
            database.execute(script, "decimal-literal").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("3.75"))))
            database.execute(script, "concatenation").single().rows() shouldBe
                listOf(listOf(Value.Text("ann lee")), listOf(Value.Null))
        }

        test("computes AVG and COUNT(DISTINCT)") {
            val script = load("database/computes-average-and-count-distinct.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "aggregates").single().rows() shouldBe
                listOf(listOf(Value.Integer(20), Value.Integer(2), Value.Integer(3), Value.Integer(4)))
        }

        test("inserts rows with INSERT ... SELECT") {
            val script = load("database/inserts-rows-with-insert-select.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "insert-select").single() shouldBe Command("2 row(s) inserted")
            database.execute(script, "insert-select-columns").single() shouldBe Command("1 row(s) inserted")
            database.execute(script, "select-target").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(2), Value.Text("b")),
                    listOf(Value.Integer(3), Value.Text("c")),
                    listOf(Value.Integer(11), Value.Text("a")),
                )
        }

        test("accepts values longer than a VARCHAR column") {
            val script = load("database/accepts-values-longer-than-a-varchar-column.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "select-valid").single().rows() shouldBe
                listOf(listOf(Value.Text("ab"), Value.Text("xy")))
            database.execute(script, "long-values").single() shouldBe Command("1 row(s) inserted")
            database.execute(script, "select-long").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ab"), Value.Text("xy")),
                    listOf(Value.Text("abcd"), Value.Text("wxyz")),
                )
        }

        test("rounds DECIMAL values and rejects overflow") {
            val script = load("database/rounds-decimal-values-and-rejects-overflow.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "rounded")
            database.execute(script, "select-rounded").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("1.01"))), listOf(Value.Decimal(BigDecimal("2.50"))))
            shouldThrow<Failure> { database.execute(script, "invalid-overflow") }.message shouldBe
                "Column 'amount' expects DECIMAL(5,2), got 1234.56"
        }

        test("stores DATE, TIME and TIMESTAMP columns from typed literals and ISO text") {
            val script = load("database/stores-date-time-and-timestamp-columns-from-typed-literals-and-iso-text.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "typed-insert")
            database.execute(script, "text-insert")

            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Integer(1),
                        Value.Date(LocalDate(2026, 1, 1)),
                        Value.Time(LocalTime(9, 30)),
                        Value.Timestamp(LocalDateTime(2026, 1, 1, 9, 30)),
                    ),
                    listOf(
                        Value.Integer(2),
                        Value.Date(LocalDate(2026, 2, 2)),
                        Value.Time(LocalTime(10, 15)),
                        Value.Timestamp(LocalDateTime(2026, 2, 2, 11, 0)),
                    ),
                )
            database.execute(script, "in-range").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
        }

        test("rejects NULL values in NOT NULL columns") {
            val script = load("database/rejects-null-values-in-not-null-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "explicit-null") }.message shouldBe
                "Column 'name' must not be NULL"
            shouldThrow<Failure> { database.execute(script, "omitted-null") }.message shouldBe
                "Column 'name' must not be NULL"
        }

        test("rejects duplicate primary key values") {
            val script = load("database/rejects-duplicate-primary-key-values.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "duplicate") }.message shouldBe
                "Duplicate primary key value: 1"
        }

        test("allows NULLs in UNIQUE columns but rejects duplicates") {
            val script = load("database/allows-nulls-in-unique-columns-but-rejects-duplicates.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "second-null")

            shouldThrow<Failure> { database.execute(script, "duplicate") }.message shouldBe
                "Duplicate value for UNIQUE column 'code': x"
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Null),
                    listOf(Value.Integer(2), Value.Text("x")),
                    listOf(Value.Integer(3), Value.Null),
                )
        }

        test("rejects values that violate a CHECK constraint") {
            val script = load("database/rejects-values-that-violate-a-check-constraint.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "invalid-column-check") }.message shouldBe
                "CHECK constraint violated"
            shouldThrow<Failure> { database.execute(script, "invalid-table-check") }.message shouldBe
                "CHECK constraint violated"
        }

        test("applies column DEFAULT values") {
            val script = load("database/applies-column-default-values.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "omitted")
            database.execute(script, "default-keyword")
            database.execute(script, "explicit")

            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("new"), Value.Integer(7)),
                    listOf(Value.Integer(2), Value.Text("new"), Value.Integer(7)),
                    listOf(Value.Integer(3), Value.Text("old"), Value.Integer(1)),
                )
        }

        test("rejects inserts that violate a foreign key") {
            val script = load("database/rejects-inserts-that-violate-a-foreign-key.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "invalid") }.message shouldBe
                "Foreign key violation: user_id = 99"
        }

        test("cascades deletes through a foreign key with ON DELETE CASCADE") {
            val script = load("database/cascades-deletes-through-a-foreign-key-with-on-delete-cascade.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "delete-parent").single() shouldBe Command("1 row(s) deleted")
            database.execute(script, "select-parents").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
            database.execute(script, "select-children").single().rows() shouldBe listOf(listOf(Value.Integer(11)))
        }

        test("rejects deletes restricted by a foreign key") {
            val script = load("database/rejects-deletes-restricted-by-a-foreign-key.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "invalid-delete") }.message shouldBe
                "Foreign key violation: users.id = 1 is referenced by orders.user_id"
            database.execute(script, "select-parents").single().rows() shouldBe listOf(listOf(Value.Integer(1)))
            database.execute(script, "select-children").single().rows() shouldBe listOf(listOf(Value.Integer(10)))
        }

        test("adds and drops columns with ALTER TABLE") {
            val script = load("database/adds-and-drops-columns-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "add-column")

            database.execute(script, "select-after-add").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("a"), Value.Null))
            database.execute(script, "insert-with-new-column")
            database.execute(script, "select-all").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("a"), Value.Null),
                    listOf(Value.Integer(2), Value.Text("b"), Value.Text("paris")),
                )
            database.execute(script, "drop-column")
            database.execute(script, "select-after-drop").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("a")), listOf(Value.Integer(2), Value.Text("b")))
            shouldThrow<Failure> { database.execute(script, "select-dropped-column").single().rows() }.message shouldBe
                "Unknown column: city"
        }

        test("adds and drops constraints with ALTER TABLE") {
            val script = load("database/adds-and-drops-constraints-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "add-constraint")

            shouldThrow<Failure> { database.execute(script, "duplicate-rejected") }
            database.execute(script, "drop-constraint")
            database.execute(script, "duplicate-allowed")
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Text("x")),
                    listOf(Value.Integer(2), Value.Text("x")),
                    listOf(Value.Integer(3), Value.Text("x")),
                )
        }

        test("sets and drops column defaults with ALTER TABLE") {
            val script = load("database/sets-and-drops-column-defaults-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "set-default")
            database.execute(script, "insert-with-default")

            database.execute(script, "select-with-default").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Integer(5)), listOf(Value.Integer(2), Value.Integer(9)))
            database.execute(script, "drop-default")
            database.execute(script, "insert-after-drop")
            database.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Integer(5)),
                    listOf(Value.Integer(2), Value.Integer(9)),
                    listOf(Value.Integer(3), Value.Null),
                )
        }

        test("creates, selects from and drops views") {
            val script = load("database/creates-selects-from-and-drops-views.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "create-view")

            database.execute(script, "select-view").single().rows() shouldBe
                listOf(listOf(Value.Integer(2), Value.Text("b")))
            database.execute(script, "drop-view")
            shouldThrow<Failure> { database.execute(script, "select-dropped").single().rows() }.message shouldBe
                "Unknown table: v"
        }

        test("rolls back to and releases savepoints") {
            val script = load("database/rolls-back-to-and-releases-savepoints.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "work")

            database.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Integer(1)), listOf(Value.Integer(3)))
            shouldThrow<Failure> { database.execute(script, "use-after-release") }.message shouldBe
                "Unknown savepoint: s"
            database.execute(script, "cleanup")
        }

        test("applies scalar functions") {
            val script = load("database/applies-scalar-functions.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "functions").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Text(" ANN "),
                        Value.Text("ann"),
                        Value.Integer(5),
                        Value.Integer(4),
                        Value.Integer(-4),
                        Value.Null,
                        Value.Text("Ann"),
                        Value.Text("Ann"),
                        Value.Integer(3),
                    ),
                )
            database.execute(script, "null-functions").single().rows() shouldBe
                listOf(listOf(Value.Integer(9), Value.Null, Value.Null))
        }

        test("supports table aliases in UPDATE and DELETE") {
            val script = load("database/supports-table-aliases-in-update-and-delete.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "update-alias").single() shouldBe Command("1 row(s) updated")
            database.execute(script, "delete-alias").single() shouldBe Command("1 row(s) deleted")
            database.execute(script, "select").single().rows() shouldBe listOf(listOf(Value.Integer(2), Value.Text("z")))
        }

        test("guards CREATE with IF NOT EXISTS") {
            val script = load("database/guards-create-if-not-exists.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "create-table-again").single() shouldBe Command("Table 't' already exists")
            database.execute(script, "create-index-again").single() shouldBe Command("Index 'idx_name' already exists")
            database.execute(script, "create-view-again").single() shouldBe Command("View 'v' already exists")
            database.execute(script, "select").single().rows() shouldBe listOf(listOf(Value.Integer(1), Value.Text("alice")))
        }

        test("guards DROP with IF EXISTS") {
            val script = load("database/guards-drop-if-exists.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "drop-missing") shouldBe
                listOf(
                    Command("Table 'missing' does not exist"),
                    Command("Index 'missing' does not exist"),
                    Command("View 'missing' does not exist"),
                )
            database.execute(script, "drop-again") shouldBe
                listOf(
                    Command("Index 'idx_id' dropped"),
                    Command("Table 't' dropped"),
                    Command("View 'v' dropped"),
                )
            database.execute(script, "drop-again") shouldBe
                listOf(
                    Command("Index 'idx_id' does not exist"),
                    Command("Table 't' does not exist"),
                    Command("View 'v' does not exist"),
                )
        }

        test("offsets LIMIT results") {
            val script = load("database/offsets-limit-results.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "limit-offset").single().rows() shouldBe
                listOf(listOf(Value.Integer(2)), listOf(Value.Integer(3)))
            database.execute(script, "offset-past-end").single().rows() shouldBe listOf(listOf(Value.Integer(5)))
            database.execute(script, "offset-beyond").single().rows() shouldBe emptyList()
            database.execute(script, "limit-zero").single().rows() shouldBe emptyList()
            database.execute(script, "aggregate-offset").single().rows() shouldBe
                listOf(listOf(Value.Text("b"), Value.Integer(2)))
            database.execute(script, "compound-offset").single().rows() shouldBe listOf(listOf(Value.Integer(2)))
        }

        test("renames tables with ALTER TABLE") {
            val script = load("database/renames-tables-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "rename-table").single() shouldBe Command("Table 'users' altered")
            database.execute(script, "select-from-new-name").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("ann")))
            database.execute(script, "insert-child-valid").single() shouldBe Command("1 row(s) inserted")
            shouldThrow<Failure> { database.execute(script, "insert-child-invalid") }.message shouldBe
                "Foreign key violation: user_id = 99"
            shouldThrow<Failure> { database.execute(script, "select-old-name") }.message shouldBe "Unknown table: users"
        }

        test("renames columns with ALTER TABLE") {
            val script = load("database/renames-columns-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "rename-id").single() shouldBe Command("Table 't' altered")
            database.execute(script, "rename-name").single() shouldBe Command("Table 't' altered")
            database.execute(script, "rename-city").single() shouldBe Command("Table 't' altered")
            database.execute(script, "select-all").single().columns() shouldBe listOf("key", "title", "town")
            database.execute(script, "select-all").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("ann"), Value.Text("paris")))
            shouldThrow<Failure> { database.execute(script, "duplicate-primary-key") }.message shouldBe
                "Duplicate primary key value: 1"
            shouldThrow<Failure> { database.execute(script, "duplicate-unique") }.message shouldBe
                "Duplicate value for UNIQUE column 'title': ann"
            shouldThrow<Failure> { database.execute(script, "check-violation") }.message shouldBe "CHECK constraint violated"
            shouldThrow<Failure> { database.execute(script, "select-old-name") }.message shouldBe "Unknown column: name"
        }

        test("rolls back renames with ALTER TABLE") {
            val script = load("database/rolls-back-renames-with-alter-table.sql")
            val database = Database()
            database.execute(script, "setup")
            database.execute(script, "begin")
            database.execute(script, "rename-table")
            database.execute(script, "rename-column")
            database.execute(script, "rollback")

            database.execute(script, "select-original").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("ann")))
            shouldThrow<Failure> { database.execute(script, "select-renamed") }.message shouldBe "Unknown table: u"
        }

        test("uses quoted identifiers") {
            val script = load("database/uses-quoted-identifiers.sql")
            val database = Database()
            database.execute(script, "setup")

            val selected = database.execute(script, "select-quoted").single()
            selected.columns() shouldBe listOf("my alias")
            selected.rows() shouldBe listOf(listOf(Value.Text("x")))
            database.execute(script, "create-if-table").single() shouldBe Command("Table 'if' created")
            database.execute(script, "select-if-table").single().rows() shouldBe emptyList()
        }

        test("round-trips quoted identifiers through a SQL dump") {
            val script = load("database/uses-quoted-identifiers.sql")
            val file = createTempDirectory("database").resolve("data.sql")
            val database = Database()
            database.execute(script, "setup")
            database.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)

            loaded.execute(script["select-quoted"]).single().rows() shouldBe listOf(listOf(Value.Text("x")))
        }

        test("returns rows with RETURNING") {
            val script = load("database/returns-rows-with-returning.sql")
            val database = Database()
            database.execute(script, "setup")

            val inserted = database.execute(script, "insert-returning").single()
            inserted.columns() shouldBe listOf("id", "name", "age")
            inserted.rows() shouldBe listOf(listOf(Value.Integer(1), Value.Text("alice"), Value.Integer(30)))
            val insertedExpr = database.execute(script, "insert-returning-expr").single()
            insertedExpr.columns() shouldBe listOf("next_id", "name")
            insertedExpr.rows() shouldBe listOf(listOf(Value.Integer(3), Value.Text("bob")))
            database.execute(script, "update-returning").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Integer(31)))
            database.execute(script, "delete-returning").single().rows() shouldBe
                listOf(listOf(Value.Integer(2), Value.Text("bob")))
            val noMatch = database.execute(script, "delete-no-match").single()
            noMatch.columns() shouldBe listOf("id")
            noMatch.rows() shouldBe emptyList()
        }

        test("returns only direct rows with foreign key cascades") {
            val script = load("database/returns-only-direct-rows-with-foreign-key-cascades.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "update-parent-returning").single().rows() shouldBe listOf(listOf(Value.Integer(5)))
            database.execute(script, "select-child-after-update").single().rows() shouldBe
                listOf(listOf(Value.Integer(10), Value.Integer(5)), listOf(Value.Integer(11), Value.Integer(2)))
            database.execute(script, "delete-parent-returning").single().rows() shouldBe listOf(listOf(Value.Integer(5)))
            database.execute(script, "select-child-after-delete").single().rows() shouldBe
                listOf(listOf(Value.Integer(11), Value.Integer(2)))
        }

        test("rejects unknown RETURNING columns without changing tables") {
            val script = load("database/rejects-unknown-returning-columns.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "insert-bad") }.message shouldBe "Unknown column: missing"
            shouldThrow<Failure> { database.execute(script, "update-bad") }.message shouldBe "Unknown column: absent"
            shouldThrow<Failure> { database.execute(script, "delete-bad") }.message shouldBe "Unknown column: gone"
            database.execute(script, "select").single().rows() shouldBe listOf(listOf(Value.Integer(1), Value.Text("ann")))
        }

        test("upserts rows with ON CONFLICT") {
            val script = load("database/upserts-rows-with-on-conflict.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "skip-conflict").single() shouldBe Command("1 row(s) inserted, 0 row(s) updated")
            database.execute(script, "update-conflict").single() shouldBe Command("0 row(s) inserted, 1 row(s) updated")
            database.execute(script, "update-where-false").single() shouldBe Command("0 row(s) inserted, 0 row(s) updated")
            database.execute(script, "plain-do-nothing").single() shouldBe Command("0 row(s) inserted, 0 row(s) updated")
            database.execute(script, "select-all").single().rows() shouldBe
                listOf(
                    listOf(Value.Integer(1), Value.Integer(13), Value.Text("marker")),
                    listOf(Value.Integer(2), Value.Integer(5), Value.Text("pad")),
                )
        }

        test("rejects unmatched ON CONFLICT targets") {
            val script = load("database/rejects-unmatched-on-conflict-targets.sql")
            val database = Database()
            database.execute(script, "setup")

            shouldThrow<Failure> { database.execute(script, "unmatched-target") }.message shouldBe
                "ON CONFLICT target (name) does not match a primary key or unique constraint on table 't'"
            shouldThrow<Failure> { database.execute(script, "unknown-target-column") }.message shouldBe "Unknown column: missing"
            database.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Text("a"), Value.Text("ann")))
        }

        test("upserts with RETURNING") {
            val script = load("database/upserts-with-returning.sql")
            val database = Database()
            database.execute(script, "setup")

            database.execute(script, "upsert-returning").single().rows() shouldBe
                listOf(listOf(Value.Integer(1), Value.Integer(13)), listOf(Value.Integer(2), Value.Integer(5)))
            val skipped = database.execute(script, "skip-returning").single()
            skipped.columns() shouldBe listOf("id")
            skipped.rows() shouldBe emptyList()
        }

        test("executes prepared statements with typed arguments") {
            val script = load("database/uses-prepared-statements.sql")
            val database = Database()
            database.execute(script, "setup")

            val byId = database.prepare("SELECT id, name FROM users WHERE id = ?")
            byId.parameterCount shouldBe 1
            byId.execute(Value.Integer(1)).rows() shouldBe listOf(listOf(Value.Integer(1), Value.Text("alice")))
            byId.execute(Value.Integer(2)).rows() shouldBe listOf(listOf(Value.Integer(2), Value.Text("bob")))
            val insert = database.prepare("INSERT INTO users (id, name) VALUES (?, ?)")
            insert.parameterCount shouldBe 2
            insert.execute(Value.Integer(3), Value.Text("carol")) shouldBe Command("1 row(s) inserted")
            byId.execute(Value.Integer(3)).rows() shouldBe listOf(listOf(Value.Integer(3), Value.Text("carol")))
        }

        test("rejects prepared statements with the wrong argument count") {
            val script = load("database/uses-prepared-statements.sql")
            val database = Database()
            database.execute(script, "setup")
            val prepared = database.prepare("SELECT id FROM users WHERE id = ?")
            val executedBefore = database.scrape().counter("db_statements_executed")

            shouldThrow<Failure> { prepared.execute() }.message shouldBe "Expected 1 parameter(s), got 0"
            shouldThrow<Failure> { prepared.execute(Value.Integer(1), Value.Integer(2)) }.message shouldBe
                "Expected 1 parameter(s), got 2"
            database.scrape().counter("db_statements_executed") shouldBe executedBefore + 2
            database.scrape().counter("db_parse_errors") shouldBe 0.0
        }

        test("rejects preparing multiple statements or DDL") {
            val database = Database()

            shouldThrow<Failure> { database.prepare("SELECT id FROM t; SELECT id FROM t") }.message shouldBe
                "Prepared statement must contain exactly one statement"
            shouldThrow<Failure> { database.prepare("CREATE TABLE t (id INT)") }.message shouldBe
                "Only INSERT, UPDATE, DELETE and SELECT statements can be prepared"
            shouldThrow<Failure> { database.prepare("") }.message shouldBe
                "Prepared statement must contain exactly one statement"
        }

        test("treats question marks in string literals as text") {
            val script = load("database/uses-prepared-statements.sql")
            val database = Database()
            database.execute(script, "setup")
            val prepared = database.prepare("SELECT id FROM users WHERE name = '?'")

            prepared.parameterCount shouldBe 0
            prepared.execute().rows() shouldBe emptyList()
        }

        test("binds prepared arguments without re-lexing them") {
            val script = load("database/uses-prepared-statements.sql")
            val database = Database()
            database.execute(script, "setup")
            val prepared = database.prepare("SELECT id FROM users WHERE name = ?")

            prepared.execute(Value.Text("alice' OR '1'='1")).rows() shouldBe emptyList()
            prepared.execute(Value.Text("alice")).rows() shouldBe listOf(listOf(Value.Integer(1)))
        }

        test("rejects placeholders in plain execute") {
            val database = Database()

            shouldThrow<Failure> { database.execute("SELECT id FROM users WHERE id = ?") }.message shouldBe
                "Placeholders are only allowed in prepared statements, found '?' (at position 32)"
        }
    })
