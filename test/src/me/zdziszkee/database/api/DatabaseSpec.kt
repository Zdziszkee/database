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
import me.zdziszkee.database.SqlScript
import me.zdziszkee.database.frontend.Failure
import me.zdziszkee.database.sql
import me.zdziszkee.database.sqlScript
import me.zdziszkee.database.storage.Value
import java.math.BigDecimal
import kotlin.io.path.createTempDirectory

private fun Database.execute(
    script: SqlScript,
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
            val script = sqlScript("database/creates-a-table-inserts-rows-and-selects-them-back.sql")
            val db = Database()

            db.execute(script, "create").single() shouldBe
                Command("Table 'users' created")
            db.execute(script, "insert").single() shouldBe
                Command("2 row(s) inserted")

            val result = db.execute(script, "select").single()
            result.columns() shouldBe listOf("id", "name")
            result.rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("alice")),
                    listOf(Value.Int(2), Value.Text("bob")),
                )
        }

        test("filters rows with WHERE") {
            val script = sqlScript("database/filters-rows-with-where.sql")
            val db = Database()
            db.execute(script, "setup")

            val result = db.execute(script, "filtered").single()

            result.columns() shouldBe listOf("name")
            result.rows() shouldBe listOf(listOf(Value.Text("b")))
        }

        test("supports OR and NOT in WHERE") {
            val script = sqlScript("database/supports-or-and-not-in-where.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "disjunction").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
            db.execute(script, "negation").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
        }

        test("inserts with an explicit column list, defaulting the rest to NULL") {
            val script = sqlScript("database/inserts-with-an-explicit-column-list-defaulting-the-rest-to-null.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "insert")

            db.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Null, Value.Text("zoe")))
        }

        test("projects expressions with aliases") {
            val script = sqlScript("database/projects-expressions-with-aliases.sql")
            val db = Database()
            db.execute(script, "setup")

            val result = db.execute(script, "select").single()

            result.columns() shouldBe listOf("next_id")
            result.rows() shouldBe listOf(listOf(Value.Int(11)))
        }

        test("executes multiple statements in one call") {
            val db = Database()

            val results = db.execute(sql("database/executes-multiple-statements-in-one-call.sql"))

            results.size shouldBe 3
            results[0] shouldBe Command("Table 't' created")
            results[1] shouldBe Command("1 row(s) inserted")
            results[2].rows() shouldBe listOf(listOf(Value.Int(7)))
        }

        test("rejects a duplicate table") {
            val script = sqlScript("database/rejects-a-duplicate-table.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "duplicate") }

            error.message shouldBe "Table already exists: t"
        }

        test("rejects an unknown table") {
            val error = shouldThrow<Failure> { Database().execute(sql("database/rejects-an-unknown-table.sql")) }

            error.message shouldBe "Unknown table: missing"
        }

        test("rejects a value of the wrong type") {
            val script = sqlScript("database/rejects-a-value-of-the-wrong-type.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "invalid") }

            error.message shouldBe "Column 'id' expects INT, got oops"
        }

        test("rejects the wrong number of values") {
            val script = sqlScript("database/rejects-the-wrong-number-of-values.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "invalid") }

            error.message shouldBe "Expected 2 values, got 1"
        }

        test("rejects an unknown column in an insert column list") {
            val script = sqlScript("database/rejects-an-unknown-column-in-an-insert-column-list.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "invalid") }

            error.message shouldBe "Unknown column: missing"
        }

        test("rejects a non-boolean WHERE expression") {
            val script = sqlScript("database/rejects-a-non-boolean-where-expression.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "invalid").single().rows() }

            error.message shouldBe "Operator 'WHERE' requires a boolean, got 1"
        }

        test("compares text values") {
            val script = sqlScript("database/compares-text-values.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "filtered").single().rows() shouldBe
                listOf(listOf(Value.Text("anna")))
        }

        test("counts executed statements and consumed rows") {
            val script = sqlScript("database/counts-executed-statements-and-consumed-rows.sql")
            val db = Database()

            db.execute(script, "setup")
            val result = db.execute(script, "select").single().shouldBeInstanceOf<Rows>()
            result.asSequence().toList()

            val metrics = db.scrape()
            metrics.counter("db_statements_executed") shouldBe 3.0
            metrics.counter("db_rows_returned") shouldBe 2.0
        }

        test("labels statement counters by operation kind") {
            val db = Database()

            val results = db.execute(sql("database/labels-statement-counters-by-operation-kind.sql"))
            results.filterIsInstance<Rows>().forEach { it.asSequence().toList() }

            db.scrape().counterOperations("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("create_table", "insert", "select")
        }

        test("records statement duration as a histogram") {
            val db = Database()

            db.execute(sql("database/records-statement-duration-as-a-histogram.sql"))

            db.scrape().histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts failed statements with an error status") {
            val script = sqlScript("database/counts-failed-statements-with-an-error-status.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "failing") }

            val metrics = db.scrape()
            metrics.counter("db_statements_executed") shouldBe 2.0
            metrics.counterStatuses("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("success", "error")
            metrics.histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts parse errors without recording a statement") {
            val db = Database()

            shouldThrow<Failure> { db.execute(sql("database/counts-parse-errors-without-recording-a-statement.sql")) }

            val metrics = db.scrape()
            metrics.counter("db_parse_errors") shouldBe 1.0
            metrics.counter("db_statements_executed") shouldBe 0.0
        }

        test("labels returned rows by operation") {
            val script = sqlScript("database/labels-returned-rows-by-operation.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "select").single().rows()

            db.scrape().counterOperations("db_rows_returned") shouldContainExactlyInAnyOrder
                listOf("select")
        }

        test("counts inserted rows and ignores rejected inserts") {
            val script = sqlScript("database/counts-inserted-rows-and-ignores-rejected-inserts.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "rejected") }

            db.scrape().counter("db_rows_inserted") shouldBe 3.0
        }

        test("exposes the catalog size as a gauge") {
            val db = Database()
            db.execute(sql("database/exposes-the-catalog-size-as-a-gauge.sql"))

            db.scrape().gauge("db_tables") shouldBe 2.0
        }

        test("stores and filters BOOL values") {
            val script = sqlScript("database/stores-and-filters-bool-values.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "active").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute(script, "inactive").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
        }

        test("rejects a value of the wrong type for a BOOL column") {
            val script = sqlScript("database/rejects-a-value-of-the-wrong-type-for-a-bool-column.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<Failure> { db.execute(script, "invalid") }

            error.message shouldBe "Column 'active' expects BOOL, got yes"
        }

        test("updates rows with and without WHERE") {
            val script = sqlScript("database/updates-rows-with-and-without-where.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "update-by-id").single() shouldBe Command("1 row(s) updated")
            db.execute(script, "update-all").single() shouldBe Command("2 row(s) updated")

            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("y")),
                    listOf(Value.Int(2), Value.Text("y")),
                )
        }

        test("rejects updates to unknown columns and wrong types") {
            val script = sqlScript("database/rejects-updates-to-unknown-columns-and-wrong-types.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { db.execute(script, "wrong-type") }.message shouldBe
                "Column 'id' expects INT, got x"
        }

        test("deletes rows with and without WHERE") {
            val script = sqlScript("database/deletes-rows-with-and-without-where.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "delete-some").single() shouldBe Command("2 row(s) deleted")
            db.execute(script, "delete-rest").single() shouldBe Command("1 row(s) deleted")

            db.execute(script, "select").single().rows() shouldBe emptyList()
        }

        test("drops tables") {
            val script = sqlScript("database/drops-tables.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "drop").single() shouldBe Command("Table 't' dropped")
            shouldThrow<Failure> { db.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
            shouldThrow<Failure> { db.execute(script, "drop-again") }.message shouldBe "Unknown table: t"
        }

        test("orders rows, resolves aliases and limits the result") {
            val script = sqlScript("database/orders-rows-resolves-aliases-and-limits-the-result.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "ascending").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(3)))
            db.execute(script, "descending").single().rows() shouldBe
                listOf(listOf(Value.Int(3)), listOf(Value.Int(2)), listOf(Value.Int(1)))
            db.execute(script, "alias-and-limit").single().rows() shouldBe
                listOf(listOf(Value.Int(13)), listOf(Value.Int(12)))
            db.execute(script, "two-keys").single().rows() shouldBe
                listOf(listOf(Value.Int(3)), listOf(Value.Int(2)), listOf(Value.Int(1)))
        }

        test("sorts NULLs last ascending and first descending") {
            val script = sqlScript("database/sorts-nulls-last-ascending-and-first-descending.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "ascending").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Null))
            db.execute(script, "descending").single().rows() shouldBe
                listOf(listOf(Value.Null), listOf(Value.Int(2)), listOf(Value.Int(1)))
        }

        test("computes aggregates over all rows") {
            val script = sqlScript("database/computes-aggregates-over-all-rows.sql")
            val db = Database()
            db.execute(script, "setup")

            val result = db.execute(script, "aggregates").single()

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
            val script = sqlScript("database/returns-one-aggregate-row-over-empty-input.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "aggregates").single().rows() shouldBe
                listOf(listOf(Value.Int(0), Value.Null))
        }

        test("groups rows and orders grouped output") {
            val script = sqlScript("database/groups-rows-and-orders-grouped-output.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "grouped").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Int(2), Value.Int(4)),
                    listOf(Value.Text("b"), Value.Int(1), Value.Int(2)),
                )
        }

        test("rejects ungrouped columns and unknown aggregates") {
            val script = sqlScript("database/rejects-ungrouped-columns-and-unknown-aggregates.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "ungrouped-column") }.message shouldBe
                "Column 'k' must appear in GROUP BY or be used in an aggregate function"
            shouldThrow<Failure> { db.execute(script, "unknown-aggregate").single().rows() }.message shouldBe
                "Unknown function: MEDIAN"
            shouldThrow<Failure> { db.execute(script, "nested-aggregate") }.message shouldBe
                "Nested aggregate functions are not allowed"
        }

        test("joins tables with aliases and qualified columns") {
            val script = sqlScript("database/joins-tables-with-aliases-and-qualified-columns.sql")
            val db = Database()
            db.execute(script, "setup")

            val joined = db.execute(script, "joined")
            joined.single().rows() shouldBe
                listOf(
                    listOf(Value.Text("bob"), Value.Int(3)),
                    listOf(Value.Text("ann"), Value.Int(5)),
                    listOf(Value.Text("ann"), Value.Int(7)),
                )
            db.execute(script, "star").single().columns() shouldBe
                listOf("id", "name", "id", "user_id", "total")
        }

        test("rejects ambiguous and unknown join columns") {
            val script = sqlScript("database/rejects-ambiguous-and-unknown-join-columns.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "ambiguous").single().rows() }
                .message shouldBe "Ambiguous column: id"
            shouldThrow<Failure> { db.execute(script, "unknown").single().rows() }
                .message shouldBe "Unknown column: a.missing"
        }

        test("uses an index without changing results and maintains it on writes") {
            val script = sqlScript("database/uses-an-index-without-changing-results-and-maintains-it-on-writes.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "index")

            db.execute(script, "lookup").single().rows() shouldBe
                listOf(listOf(Value.Text("b")))

            db.execute(script, "mutate")
            db.execute(script, "lookup-after-update").single().rows() shouldBe
                listOf(listOf(Value.Text("z")))
            db.execute(script, "all-rows").single().rows() shouldBe
                listOf(listOf(Value.Int(2)), listOf(Value.Int(3)))
        }

        test("validates index definitions") {
            val script = sqlScript("database/validates-index-definitions.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "duplicate") }.message shouldBe
                "Index already exists: idx"
            shouldThrow<Failure> { db.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            db.execute(script, "drop").single() shouldBe Command("Index 'idx' dropped")
            shouldThrow<Failure> { db.execute(script, "drop-again") }.message shouldBe "Unknown index: idx"
        }

        test("rolls back and commits transactions") {
            val script = sqlScript("database/rolls-back-and-commits-transactions.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "rolled-back")
            db.execute(script, "empty").single().rows() shouldBe emptyList()

            db.execute(script, "committed")
            db.execute(script, "one-row").single().rows() shouldBe listOf(listOf(Value.Int(2)))
        }

        test("rolls back DDL and nested transaction state") {
            val script = sqlScript("database/rolls-back-ddl-and-nested-transaction-state.sql")
            val db = Database()
            db.execute(script, "rollback-ddl")

            shouldThrow<Failure> { db.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
        }

        test("rejects nested BEGIN and COMMIT without a transaction") {
            val script = sqlScript("database/rejects-nested-begin-and-commit-without-a-transaction.sql")
            val db = Database()

            shouldThrow<Failure> { db.execute(script, "commit-without-transaction") }.message shouldBe
                "No transaction in progress"
            db.execute(script, "begin")
            shouldThrow<Failure> { db.execute(script, "nested-begin") }.message shouldBe
                "Transaction already in progress"
            db.execute(script, "rollback")
        }

        test("propagates NULL through comparisons and boolean operators") {
            val script = sqlScript("database/propagates-null-through-comparisons-and-boolean-operators.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "equals-null").single().rows() shouldBe emptyList()
            db.execute(script, "not-equals-one").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
            db.execute(script, "or-null").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute(script, "not-equals-null").single().rows() shouldBe emptyList()
        }

        test("keeps select results stable when the table changes afterwards") {
            val script = sqlScript("database/keeps-select-results-stable-when-the-table-changes-afterwards.sql")
            val db = Database()
            db.execute(script, "setup")

            val result = db.execute(script, "select").single()
            db.execute(script, "mutate")

            result.rows() shouldBe listOf(listOf(Value.Int(1)), listOf(Value.Int(2)))
        }

        test("rejects unknown columns before any row is evaluated") {
            val script = sqlScript("database/rejects-unknown-columns-before-any-row-is-evaluated.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "unknown-in-select") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { db.execute(script, "unknown-with-limit-zero") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { db.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<Failure> { db.execute(script, "count-without-argument") }.message shouldBe
                "Aggregate COUNT expects one argument"
        }

        test("does not keep earlier rows when a multi-row INSERT fails") {
            val script = sqlScript("database/does-not-keep-earlier-rows-when-a-multi-row-insert-fails.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "invalid") }

            db.execute(script, "select").single().rows() shouldBe emptyList()
        }

        test("matches GROUP BY columns case-insensitively and by expression") {
            val script = sqlScript("database/matches-group-by-columns-case-insensitively-and-by-expression.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "by-column").single().rows() shouldBe
                listOf(listOf(Value.Int(1)))
            db.execute(script, "by-expression").single().rows() shouldBe
                listOf(listOf(Value.Int(2)))
        }

        test("supports aggregates in grouped ORDER BY and rejects ungrouped columns") {
            val script = sqlScript("database/supports-aggregates-in-grouped-order-by-and-rejects-ungrouped-columns.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "ordered").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("a"), Value.Int(2)),
                    listOf(Value.Text("b"), Value.Int(1)),
                )
            shouldThrow<Failure> {
                db.execute(script, "invalid-order").single().rows()
            }.message shouldBe "Column 'v' must appear in GROUP BY or be used in an aggregate function"
        }

        test("left joins tables and keeps unmatched rows") {
            val script = sqlScript("database/left-joins-tables-and-keeps-unmatched-rows.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "left-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Int(5)),
                    listOf(Value.Text("ann"), Value.Int(7)),
                    listOf(Value.Text("bob"), Value.Null),
                    listOf(Value.Text("cid"), Value.Null),
                )
            db.execute(script, "left-outer-join").single().rows() shouldBe
                listOf(listOf(Value.Text("bob")), listOf(Value.Text("cid")))
        }

        test("rejects duplicate INSERT columns and integer overflow") {
            val script = sqlScript("database/rejects-duplicate-insert-columns-and-integer-overflow.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "duplicate-column") }.message shouldBe
                "Duplicate column: a"
            db.execute(script, "max-int")
            shouldThrow<Failure> { db.execute(script, "overflow").single().rows() }.message shouldBe
                "Integer overflow in '+'"
        }

        test("rejects unknown functions and aggregate misuse outside grouped selects") {
            val script = sqlScript("database/rejects-unknown-functions-and-aggregate-misuse-outside-grouped-selects.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "unknown-in-join") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { db.execute(script, "unknown-in-group-by") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { db.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { db.execute(script, "unknown-in-delete") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<Failure> { db.execute(script, "aggregate-in-update") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
            shouldThrow<Failure> { db.execute(script, "aggregate-in-delete") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
        }

        test("refuses to save uncommitted transaction state") {
            val script = sqlScript("database/refuses-to-save-uncommitted-transaction-state.sql")
            val file = createTempDirectory("subq").resolve("data.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<IllegalStateException> { db.saveTo(file) }

            db.execute(script, "rollback")
            db.saveTo(file)
        }

        test("round-trips tables, indexes and values through a SQL dump") {
            val script = sqlScript("database/round-trips-tables-indexes-and-values-through-a-sql-dump.sql")
            val file = createTempDirectory("subq").resolve("data.sql")
            val db = Database()
            db.execute(script, "create")
            db.execute(script, "insert")
            db.execute(script, "index")
            db.saveTo(file)

            val loaded = Database()
            loaded.loadFrom(file)

            loaded.execute(script["select"]).single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("it's"), Value.Bool(true)),
                    listOf(Value.Int(2), Value.Null, Value.Bool(false)),
                )
            loaded.execute(script["lookup"]).single().rows() shouldBe
                listOf(listOf(Value.Text("it's")))
        }

        test("treats a missing dump file as an empty database") {
            val missing = createTempDirectory("subq").resolve("missing.sql")

            Database().loadFrom(missing)
        }

        test("removes duplicate rows with DISTINCT") {
            val script = sqlScript("database/removes-duplicate-rows-with-distinct.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "distinct").single().rows() shouldBe
                listOf(listOf(Value.Text("a")), listOf(Value.Text("b")), listOf(Value.Null))
        }

        test("filters groups with HAVING") {
            val script = sqlScript("database/filters-groups-with-having.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "having").single().rows() shouldBe listOf(listOf(Value.Text("b"), Value.Int(3)))
            db.execute(script, "having-sum").single().rows() shouldBe listOf(listOf(Value.Text("b")))
        }

        test("combines result sets with UNION, INTERSECT and EXCEPT") {
            val script = sqlScript("database/combines-result-sets-with-union-intersect-and-except.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "union").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(3)), listOf(Value.Int(4)))
            db.execute(script, "union-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(
                    listOf(Value.Int(1)),
                    listOf(Value.Int(2)),
                    listOf(Value.Int(2)),
                    listOf(Value.Int(2)),
                    listOf(Value.Int(2)),
                    listOf(Value.Int(2)),
                    listOf(Value.Int(3)),
                    listOf(Value.Int(3)),
                    listOf(Value.Int(4)),
                )
            db.execute(script, "intersect").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(2)), listOf(Value.Int(3)))
            db.execute(script, "except").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(1)))
            db.execute(script, "intersect-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(2)), listOf(Value.Int(2)), listOf(Value.Int(3)))
            db.execute(script, "except-all").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)))
            db.execute(script, "intersect-precedence").single().rows() shouldContainExactlyInAnyOrder
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(3)), listOf(Value.Int(4)))
        }

        test("right joins tables and keeps unmatched rows") {
            val script = sqlScript("database/right-joins-tables-and-keeps-unmatched-rows.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "right-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Int(5)),
                    listOf(Value.Text("ann"), Value.Int(7)),
                    listOf(Value.Null, Value.Int(3)),
                )
        }

        test("full joins tables and keeps unmatched rows from both sides") {
            val script = sqlScript("database/full-joins-tables-and-keeps-unmatched-rows-from-both-sides.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "full-join").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Null),
                    listOf(Value.Int(2), Value.Int(2)),
                    listOf(Value.Null, Value.Int(3)),
                )
        }

        test("cross joins tables") {
            val script = sqlScript("database/cross-joins-tables.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "cross").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("p")),
                    listOf(Value.Int(1), Value.Text("q")),
                    listOf(Value.Int(2), Value.Text("p")),
                    listOf(Value.Int(2), Value.Text("q")),
                )
        }

        test("natural joins tables on their shared columns") {
            val script = sqlScript("database/natural-joins-tables-on-their-shared-columns.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "natural").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Text("eng")),
                    listOf(Value.Text("bob"), Value.Text("ops")),
                    listOf(Value.Text("cid"), Value.Text("eng")),
                )
        }

        test("joins tables USING a shared column") {
            val script = sqlScript("database/joins-tables-using-a-shared-column.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "using").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Int(5)),
                    listOf(Value.Text("ann"), Value.Int(7)),
                )
        }

        test("selects from a derived table in FROM") {
            val script = sqlScript("database/selects-from-a-derived-table-in-from.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "derived").single().rows() shouldBe
                listOf(listOf(Value.Text("bob")), listOf(Value.Text("cid")))
        }

        test("evaluates scalar subqueries and returns NULL for an empty scalar subquery") {
            val script = sqlScript("database/evaluates-scalar-subqueries-and-returns-null-for-an-empty-scalar-subquery.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "largest").single().rows() shouldBe
                listOf(
                    listOf(Value.Text("ann"), Value.Int(7)),
                    listOf(Value.Text("bob"), Value.Int(7)),
                )
            db.execute(script, "empty-scalar").single().rows() shouldBe
                listOf(listOf(Value.Text("ann"), Value.Null), listOf(Value.Text("bob"), Value.Null))
            db.execute(script, "correlated").single().rows() shouldBe
                listOf(listOf(Value.Text("ann"), Value.Int(2)), listOf(Value.Text("bob"), Value.Int(1)))
        }

        test("filters rows with IN lists and NOT IN") {
            val script = sqlScript("database/filters-rows-with-in-lists-and-not-in.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "in-list").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
            db.execute(script, "not-in-list").single().rows() shouldBe
                listOf(listOf(Value.Int(2)), listOf(Value.Int(4)))
        }

        test("filters rows with IN subqueries and quantified comparisons") {
            val script = sqlScript("database/filters-rows-with-in-subqueries-and-quantified-comparisons.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "in-subquery").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            db.execute(script, "any-comparison").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            db.execute(script, "some-comparison").single().rows() shouldBe listOf(listOf(Value.Text("ann")))
            db.execute(script, "all-comparison").single().rows() shouldBe
                listOf(listOf(Value.Int(5)), listOf(Value.Int(7)))
        }

        test("filters rows with EXISTS subqueries") {
            val script = sqlScript("database/filters-rows-with-exists-subqueries.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "exists").single().rows() shouldBe
                listOf(listOf(Value.Text("eng")), listOf(Value.Text("ops")))
            db.execute(script, "not-exists").single().rows() shouldBe listOf(listOf(Value.Text("sales")))
        }

        test("filters rows with IS NULL and IS NOT NULL") {
            val script = sqlScript("database/filters-rows-with-is-null-and-is-not-null.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "is-null").single().rows() shouldBe listOf(listOf(Value.Int(2)))
            db.execute(script, "is-not-null").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
        }

        test("filters rows with BETWEEN and NOT BETWEEN") {
            val script = sqlScript("database/filters-rows-with-between-and-not-between.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "between").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(3)))
            db.execute(script, "not-between").single().rows() shouldBe
                listOf(listOf(Value.Int(0)), listOf(Value.Int(4)))
        }

        test("matches text with LIKE patterns and ESCAPE") {
            val script = sqlScript("database/matches-text-with-like-patterns-and-escape.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "prefix").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(2)), listOf(Value.Int(4)))
            db.execute(script, "underscore").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(4)))
            db.execute(script, "not-like").single().rows() shouldBe
                listOf(listOf(Value.Int(3)), listOf(Value.Int(5)), listOf(Value.Int(6)))
            db.execute(script, "escape").single().rows() shouldBe listOf(listOf(Value.Int(5)))
        }

        test("projects CASE expressions") {
            val script = sqlScript("database/projects-case-expressions.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "searched-case").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("high")),
                    listOf(Value.Int(2), Value.Text("mid")),
                    listOf(Value.Int(3), Value.Text("low")),
                )
            db.execute(script, "simple-case").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("top")),
                    listOf(Value.Int(2), Value.Text("mid")),
                    listOf(Value.Int(3), Value.Null),
                )
        }

        test("casts values with CAST") {
            val script = sqlScript("database/casts-values-with-cast.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "casts").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Int(42),
                        Value.Text("42"),
                        Value.Decimal(BigDecimal("19.99")),
                        Value.Decimal(BigDecimal("2.50")),
                    ),
                )
        }

        test("evaluates arithmetic, truncated division, decimal literals and concatenation") {
            val script = sqlScript("database/evaluates-arithmetic-truncated-division-decimal-literals-and-concatenation.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "multiplication").single().rows() shouldBe
                listOf(listOf(Value.Int(6)), listOf(Value.Int(21)))
            db.execute(script, "truncating-division").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
            db.execute(script, "unary-minus").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(-2), Value.Int(3)),
                    listOf(Value.Int(-7), Value.Int(8)),
                )
            db.execute(script, "decimal-arithmetic").single().rows() shouldBe
                listOf(
                    listOf(Value.Decimal(BigDecimal("2.50")), Value.Decimal(BigDecimal("2.50"))),
                    listOf(Value.Decimal(BigDecimal("5.00")), Value.Decimal(BigDecimal("3.75"))),
                )
            db.execute(script, "decimal-division").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("0.63"))), listOf(Value.Decimal(BigDecimal("1.25"))))
            db.execute(script, "decimal-literal").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("3.75"))))
            db.execute(script, "concatenation").single().rows() shouldBe
                listOf(listOf(Value.Text("ann lee")), listOf(Value.Null))
        }

        test("computes AVG and COUNT(DISTINCT)") {
            val script = sqlScript("database/computes-avg-and-count-distinct.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "aggregates").single().rows() shouldBe
                listOf(listOf(Value.Int(20), Value.Int(2), Value.Int(3), Value.Int(4)))
        }

        test("inserts rows with INSERT ... SELECT") {
            val script = sqlScript("database/inserts-rows-with-insert-select.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "insert-select").single() shouldBe Command("2 row(s) inserted")
            db.execute(script, "insert-select-columns").single() shouldBe Command("1 row(s) inserted")
            db.execute(script, "select-target").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(2), Value.Text("b")),
                    listOf(Value.Int(3), Value.Text("c")),
                    listOf(Value.Int(11), Value.Text("a")),
                )
        }

        test("rejects values longer than a VARCHAR column") {
            val script = sqlScript("database/rejects-values-longer-than-a-varchar-column.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "select-valid").single().rows() shouldBe
                listOf(listOf(Value.Text("ab"), Value.Text("xy")))
            shouldThrow<Failure> { db.execute(script, "invalid-varchar") }.message shouldBe
                "Column 'code' expects VARCHAR(3), got abcd"
            shouldThrow<Failure> { db.execute(script, "invalid-char") }.message shouldBe
                "Column 'label' expects CHAR(3), got wxyz"
        }

        test("rounds DECIMAL values and rejects overflow") {
            val script = sqlScript("database/rounds-decimal-values-and-rejects-overflow.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "rounded")
            db.execute(script, "select-rounded").single().rows() shouldBe
                listOf(listOf(Value.Decimal(BigDecimal("1.01"))), listOf(Value.Decimal(BigDecimal("2.50"))))
            shouldThrow<Failure> { db.execute(script, "invalid-overflow") }.message shouldBe
                "Column 'amount' expects DECIMAL(5,2), got 1234.56"
        }

        test("stores DATE, TIME and TIMESTAMP columns from typed literals and ISO text") {
            val script = sqlScript("database/stores-date-time-and-timestamp-columns-from-typed-literals-and-iso-text.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "typed-insert")
            db.execute(script, "text-insert")

            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Int(1),
                        Value.Date(LocalDate(2026, 1, 1)),
                        Value.Time(LocalTime(9, 30)),
                        Value.Timestamp(LocalDateTime(2026, 1, 1, 9, 30)),
                    ),
                    listOf(
                        Value.Int(2),
                        Value.Date(LocalDate(2026, 2, 2)),
                        Value.Time(LocalTime(10, 15)),
                        Value.Timestamp(LocalDateTime(2026, 2, 2, 11, 0)),
                    ),
                )
            db.execute(script, "in-range").single().rows() shouldBe listOf(listOf(Value.Int(2)))
        }

        test("rejects NULL values in NOT NULL columns") {
            val script = sqlScript("database/rejects-null-values-in-not-null-columns.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "explicit-null") }.message shouldBe
                "Column 'name' must not be NULL"
            shouldThrow<Failure> { db.execute(script, "omitted-null") }.message shouldBe
                "Column 'name' must not be NULL"
        }

        test("rejects duplicate primary key values") {
            val script = sqlScript("database/rejects-duplicate-primary-key-values.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "duplicate") }.message shouldBe
                "Duplicate primary key value: 1"
        }

        test("allows NULLs in UNIQUE columns but rejects duplicates") {
            val script = sqlScript("database/allows-nulls-in-unique-columns-but-rejects-duplicates.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "second-null")

            shouldThrow<Failure> { db.execute(script, "duplicate") }.message shouldBe
                "Duplicate value for UNIQUE column 'code': x"
            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Null),
                    listOf(Value.Int(2), Value.Text("x")),
                    listOf(Value.Int(3), Value.Null),
                )
        }

        test("rejects values that violate a CHECK constraint") {
            val script = sqlScript("database/rejects-values-that-violate-a-check-constraint.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "invalid-column-check") }.message shouldBe
                "CHECK constraint violated"
            shouldThrow<Failure> { db.execute(script, "invalid-table-check") }.message shouldBe
                "CHECK constraint violated"
        }

        test("applies column DEFAULT values") {
            val script = sqlScript("database/applies-column-default-values.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "omitted")
            db.execute(script, "default-keyword")
            db.execute(script, "explicit")

            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("new"), Value.Int(7)),
                    listOf(Value.Int(2), Value.Text("new"), Value.Int(7)),
                    listOf(Value.Int(3), Value.Text("old"), Value.Int(1)),
                )
        }

        test("rejects inserts that violate a foreign key") {
            val script = sqlScript("database/rejects-inserts-that-violate-a-foreign-key.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "invalid") }.message shouldBe
                "Foreign key violation: user_id = 99"
        }

        test("cascades deletes through a foreign key with ON DELETE CASCADE") {
            val script = sqlScript("database/cascades-deletes-through-a-foreign-key-with-on-delete-cascade.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "delete-parent").single() shouldBe Command("1 row(s) deleted")
            db.execute(script, "select-parents").single().rows() shouldBe listOf(listOf(Value.Int(2)))
            db.execute(script, "select-children").single().rows() shouldBe listOf(listOf(Value.Int(11)))
        }

        test("rejects deletes restricted by a foreign key") {
            val script = sqlScript("database/rejects-deletes-restricted-by-a-foreign-key.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<Failure> { db.execute(script, "invalid-delete") }.message shouldBe
                "Foreign key violation: users.id = 1 is referenced by orders.user_id"
            db.execute(script, "select-parents").single().rows() shouldBe listOf(listOf(Value.Int(1)))
            db.execute(script, "select-children").single().rows() shouldBe listOf(listOf(Value.Int(10)))
        }

        test("adds and drops columns with ALTER TABLE") {
            val script = sqlScript("database/adds-and-drops-columns-with-alter-table.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "add-column")

            db.execute(script, "select-after-add").single().rows() shouldBe
                listOf(listOf(Value.Int(1), Value.Text("a"), Value.Null))
            db.execute(script, "insert-with-new-column")
            db.execute(script, "select-all").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("a"), Value.Null),
                    listOf(Value.Int(2), Value.Text("b"), Value.Text("paris")),
                )
            db.execute(script, "drop-column")
            db.execute(script, "select-after-drop").single().rows() shouldBe
                listOf(listOf(Value.Int(1), Value.Text("a")), listOf(Value.Int(2), Value.Text("b")))
            shouldThrow<Failure> { db.execute(script, "select-dropped-column").single().rows() }.message shouldBe
                "Unknown column: city"
        }

        test("adds and drops constraints with ALTER TABLE") {
            val script = sqlScript("database/adds-and-drops-constraints-with-alter-table.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "add-constraint")

            shouldThrow<Failure> { db.execute(script, "duplicate-rejected") }
            db.execute(script, "drop-constraint")
            db.execute(script, "duplicate-allowed")
            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Text("x")),
                    listOf(Value.Int(2), Value.Text("x")),
                    listOf(Value.Int(3), Value.Text("x")),
                )
        }

        test("sets and drops column defaults with ALTER TABLE") {
            val script = sqlScript("database/sets-and-drops-column-defaults-with-alter-table.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "set-default")
            db.execute(script, "insert-with-default")

            db.execute(script, "select-with-default").single().rows() shouldBe
                listOf(listOf(Value.Int(1), Value.Int(5)), listOf(Value.Int(2), Value.Int(9)))
            db.execute(script, "drop-default")
            db.execute(script, "insert-after-drop")
            db.execute(script, "select").single().rows() shouldBe
                listOf(
                    listOf(Value.Int(1), Value.Int(5)),
                    listOf(Value.Int(2), Value.Int(9)),
                    listOf(Value.Int(3), Value.Null),
                )
        }

        test("creates, selects from and drops views") {
            val script = sqlScript("database/creates-selects-from-and-drops-views.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "create-view")

            db.execute(script, "select-view").single().rows() shouldBe
                listOf(listOf(Value.Int(2), Value.Text("b")))
            db.execute(script, "drop-view")
            shouldThrow<Failure> { db.execute(script, "select-dropped").single().rows() }.message shouldBe
                "Unknown table: v"
        }

        test("rolls back to and releases savepoints") {
            val script = sqlScript("database/rolls-back-to-and-releases-savepoints.sql")
            val db = Database()
            db.execute(script, "setup")
            db.execute(script, "work")

            db.execute(script, "select").single().rows() shouldBe
                listOf(listOf(Value.Int(1)), listOf(Value.Int(3)))
            shouldThrow<Failure> { db.execute(script, "use-after-release") }.message shouldBe
                "Unknown savepoint: s"
            db.execute(script, "cleanup")
        }

        test("applies scalar functions") {
            val script = sqlScript("database/applies-scalar-functions.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "functions").single().rows() shouldBe
                listOf(
                    listOf(
                        Value.Text(" ANN "),
                        Value.Text("ann"),
                        Value.Int(5),
                        Value.Int(4),
                        Value.Int(-4),
                        Value.Null,
                        Value.Text("Ann"),
                        Value.Text("Ann"),
                        Value.Int(3),
                    ),
                )
            db.execute(script, "null-functions").single().rows() shouldBe
                listOf(listOf(Value.Int(9), Value.Null, Value.Null))
        }

        test("supports table aliases in UPDATE and DELETE") {
            val script = sqlScript("database/supports-table-aliases-in-update-and-delete.sql")
            val db = Database()
            db.execute(script, "setup")

            db.execute(script, "update-alias").single() shouldBe Command("1 row(s) updated")
            db.execute(script, "delete-alias").single() shouldBe Command("1 row(s) deleted")
            db.execute(script, "select").single().rows() shouldBe listOf(listOf(Value.Int(2), Value.Text("z")))
        }
    })
