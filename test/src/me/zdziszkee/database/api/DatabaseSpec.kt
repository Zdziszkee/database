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
import me.zdziszkee.database.SqlScript
import me.zdziszkee.database.frontend.SqlException
import me.zdziszkee.database.sql
import me.zdziszkee.database.sqlScript
import me.zdziszkee.database.storage.Value
import java.nio.file.Files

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

            val error = shouldThrow<SqlException> { db.execute(script, "duplicate") }

            error.message shouldBe "Table already exists: t"
        }

        test("rejects an unknown table") {
            val error = shouldThrow<SqlException> { Database().execute(sql("database/rejects-an-unknown-table.sql")) }

            error.message shouldBe "Unknown table: missing"
        }

        test("rejects a value of the wrong type") {
            val script = sqlScript("database/rejects-a-value-of-the-wrong-type.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<SqlException> { db.execute(script, "invalid") }

            error.message shouldBe "Column 'id' expects INT, got oops"
        }

        test("rejects the wrong number of values") {
            val script = sqlScript("database/rejects-the-wrong-number-of-values.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<SqlException> { db.execute(script, "invalid") }

            error.message shouldBe "Expected 2 values, got 1"
        }

        test("rejects an unknown column in an insert column list") {
            val script = sqlScript("database/rejects-an-unknown-column-in-an-insert-column-list.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<SqlException> { db.execute(script, "invalid") }

            error.message shouldBe "Unknown column: missing"
        }

        test("rejects a non-boolean WHERE expression") {
            val script = sqlScript("database/rejects-a-non-boolean-where-expression.sql")
            val db = Database()
            db.execute(script, "setup")

            val error = shouldThrow<SqlException> { db.execute(script, "invalid").single().rows() }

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

            shouldThrow<SqlException> { db.execute(script, "failing") }

            val metrics = db.scrape()
            metrics.counter("db_statements_executed") shouldBe 2.0
            metrics.counterStatuses("db_statements_executed") shouldContainExactlyInAnyOrder
                listOf("success", "error")
            metrics.histogramCount("db_statement_duration_seconds") shouldBe 2
        }

        test("counts parse errors without recording a statement") {
            val db = Database()

            shouldThrow<SqlException> { db.execute(sql("database/counts-parse-errors-without-recording-a-statement.sql")) }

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

            shouldThrow<SqlException> { db.execute(script, "rejected") }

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

            val error = shouldThrow<SqlException> { db.execute(script, "invalid") }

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

            shouldThrow<SqlException> { db.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute(script, "wrong-type") }.message shouldBe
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
            shouldThrow<SqlException> { db.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
            shouldThrow<SqlException> { db.execute(script, "drop-again") }.message shouldBe "Unknown table: t"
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

            shouldThrow<SqlException> { db.execute(script, "ungrouped-column") }.message shouldBe
                "Column 'k' must appear in GROUP BY or be used in an aggregate function"
            shouldThrow<SqlException> { db.execute(script, "unknown-aggregate").single().rows() }.message shouldBe
                "Unknown function: MEDIAN"
            shouldThrow<SqlException> { db.execute(script, "nested-aggregate") }.message shouldBe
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

            shouldThrow<SqlException> { db.execute(script, "ambiguous").single().rows() }
                .message shouldBe "Ambiguous column: id"
            shouldThrow<SqlException> { db.execute(script, "unknown").single().rows() }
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

            shouldThrow<SqlException> { db.execute(script, "duplicate") }.message shouldBe
                "Index already exists: idx"
            shouldThrow<SqlException> { db.execute(script, "unknown-column") }.message shouldBe
                "Unknown column: missing"
            db.execute(script, "drop").single() shouldBe Command("Index 'idx' dropped")
            shouldThrow<SqlException> { db.execute(script, "drop-again") }.message shouldBe "Unknown index: idx"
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

            shouldThrow<SqlException> { db.execute(script, "select-dropped") }.message shouldBe "Unknown table: t"
        }

        test("rejects nested BEGIN and COMMIT without a transaction") {
            val script = sqlScript("database/rejects-nested-begin-and-commit-without-a-transaction.sql")
            val db = Database()

            shouldThrow<SqlException> { db.execute(script, "commit-without-transaction") }.message shouldBe
                "No transaction in progress"
            db.execute(script, "begin")
            shouldThrow<SqlException> { db.execute(script, "nested-begin") }.message shouldBe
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

            shouldThrow<SqlException> { db.execute(script, "unknown-in-select") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute(script, "unknown-with-limit-zero") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown column: missing"
            shouldThrow<SqlException> { db.execute(script, "count-without-argument") }.message shouldBe
                "Aggregate COUNT expects one argument"
        }

        test("does not keep earlier rows when a multi-row INSERT fails") {
            val script = sqlScript("database/does-not-keep-earlier-rows-when-a-multi-row-insert-fails.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<SqlException> { db.execute(script, "invalid") }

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
            shouldThrow<SqlException> {
                db.execute(script, "invalid-order").single().rows()
            }.message shouldBe "Column 'v' must appear in GROUP BY or be used in an aggregate function"
        }

        test("rejects join modifiers it does not implement") {
            val script = sqlScript("database/rejects-join-modifiers-it-does-not-implement.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<SqlException> { db.execute(script, "left-join") }.message shouldBe
                "Only INNER JOIN is supported, found 'LEFT' (at position 16)"
        }

        test("rejects duplicate INSERT columns and integer overflow") {
            val script = sqlScript("database/rejects-duplicate-insert-columns-and-integer-overflow.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<SqlException> { db.execute(script, "duplicate-column") }.message shouldBe
                "Duplicate column: a"
            db.execute(script, "max-int")
            shouldThrow<SqlException> { db.execute(script, "overflow").single().rows() }.message shouldBe
                "Integer overflow in '+'"
        }

        test("rejects unknown functions and aggregate misuse outside grouped selects") {
            val script = sqlScript("database/rejects-unknown-functions-and-aggregate-misuse-outside-grouped-selects.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<SqlException> { db.execute(script, "unknown-in-join") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute(script, "unknown-in-group-by") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute(script, "unknown-in-update") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute(script, "unknown-in-delete") }.message shouldBe
                "Unknown function: FOO"
            shouldThrow<SqlException> { db.execute(script, "aggregate-in-update") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
            shouldThrow<SqlException> { db.execute(script, "aggregate-in-delete") }.message shouldBe
                "Aggregate function 'COUNT' is not allowed here"
        }

        test("refuses to save uncommitted transaction state") {
            val script = sqlScript("database/refuses-to-save-uncommitted-transaction-state.sql")
            val file = Files.createTempDirectory("subq").resolve("data.sql")
            val db = Database()
            db.execute(script, "setup")

            shouldThrow<IllegalStateException> { db.saveTo(file) }

            db.execute(script, "rollback")
            db.saveTo(file)
        }

        test("round-trips tables, indexes and values through a SQL dump") {
            val script = sqlScript("database/round-trips-tables-indexes-and-values-through-a-sql-dump.sql")
            val file = Files.createTempDirectory("subq").resolve("data.sql")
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
            val missing = Files.createTempDirectory("subq").resolve("missing.sql")

            Database().loadFrom(missing)
        }
    })
