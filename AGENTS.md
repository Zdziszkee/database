# AGENTS.md

Guidelines for agents and contributors working in this repository.

## Project

SubQ is a small SQL database with an interactive REPL, written in Kotlin/JVM.
It has its own lexer, recursive-descent parser, AST, executor, catalog and
OpenTelemetry-based observability.

- Language: Kotlin, JVM only
- Build: Gradle 9.9.3, Kotlin DSL (`build.gradle.kts`)
- Kotlin version: pinned in `build.gradle.kts` (2.5.0 at the time of writing)
- Tests: Kotest (`FunSpec`) on JUnit 5

## Commands

Use the Gradle wrapper, not a global Gradle install:

- `./gradlew compileKotlin` - compile the main module
- `./gradlew test` - run the tests
- `./gradlew ktlintCheck` - formatting/lint check
- `./gradlew detekt` - static analysis
- `./gradlew build` - all of the above plus packaging

IDE-only inspections (the Kotlin LSP Zed uses) are not covered by ktlint,
detekt or the compiler. Run them outside Gradle, because the LSP imports the
project over BSP by launching Gradle itself and would deadlock against a running
Gradle command:

- `./gradlew :lsp-check:installDist && lsp-check/build/install/lsp-check/bin/lsp-check` -
  IDE inspections; set `KOTLIN_LSP` if the server is not in a Zed extension
  install

A change is done only when compile, tests, ktlint and detekt all pass.
Compilation runs with `-Werror`: warnings are build failures.

## Layout and dependency direction

```
src/me/zdziszkee/database/
  Main.kt          REPL entry point
  api/             public surface: Database, QueryResult, RowIterator
  catalog/         schema objects and in-memory table storage
  data/            Row and Value
  exec/            statement execution and row iterators
  observability/   OpenTelemetry wiring
  sql/             Lexer, Parser, Token, SqlException
  sql/ast/         Statement and Expression AST
test/              Kotest specs, mirrors the main package structure
```

Respect the layering, from lowest to highest:

- `data` - shared kernel (`Row`, `Value`); depends only on the standard library.
- `sql` - tokens, lexer, parser, AST and `SqlException`; may depend on `data`.
- `catalog` - schema objects and table storage; may depend on `data` and `sql`.
- `exec` - statement execution and row iterators; may depend on `data`, `sql`,
  `catalog` and the public contract types in `api`.
- `observability` - OpenTelemetry wiring; a support module, only `api` and
  `Main` may depend on it.
- `api` - the public facade (`Database`, `QueryResult`, `RowIterator`); may
  depend on everything below it.
- `Main` - the composition root; wires `api`, `observability` and process
  concerns.

Modularity and coupling rules:

- A module may only depend on modules below it. Never add an upward dependency
  (`sql` must not know about `exec`, `catalog`, telemetry or the REPL).
- Do not add package cycles. The one allowed exception is the `api` ↔ `exec`
  contract: `exec` may use `QueryResult` and `RowIterator`, never `Database`
  internals. If two other modules need each other, move the shared abstraction
  down or define an interface owned by the consumer.
- Depend on types and interfaces, not concrete implementations. `RowIterator`
  lives in `api` because callers consume it; its implementations stay in `exec`.
- Expose the smallest surface possible. Use `internal` for module-wide
  implementation details and `private` within a file.
- Keep the core pure: no I/O, logging or OpenTelemetry types in `data`, `sql`,
  `catalog` or `exec`. Edge modules (`Main`, `observability`, `api`) own side
  effects.
- `data` is the shared kernel: keep it small, immutable and dependency-free.
  Every type added there couples all modules, so justify it.
- Prefer composition over inheritance, and sealed hierarchies for closed sets.
- Do not add a dependency for something the standard library does. A new
  third-party dependency needs a reason and belongs in the module that uses it.
- Packages are the module boundary today. If a package must be reused
  independently, promote it to a Gradle subproject instead of reaching across
  package internals.

## Code style

- Follow the official Kotlin coding conventions.
- 4 spaces, LF, final newline, max line length 140 (`.editorconfig`).
- ktlint is configured with the official style and experimental rules; do not
  reformat files by hand in a way ktlint disagrees with.
- Trailing commas in multi-line parameter/argument lists.
- Keep opening braces on the same line; use expression bodies for simple
  functions and block bodies when the logic needs steps.
- Prefer `val` over `var`; keep mutation local to the owner (`Lexer`, `Parser`,
  `Catalog`, iterators) and expose immutable views.
- Prefer immutable collections (`listOf`, `map`) at API boundaries; use
  `MutableList` only for internal accumulation.
- Model closed sets with `sealed interface` + `data class`/`data object` and
  handle them with exhaustive `when` (no `else` that hides a new case).
- Use `data class` for pure data, `enum` for fixed simple sets, and a plain
  class when identity matters (see `Table`).
- Prefer default parameter values over overloads.
- Use `when` over `if` chains when matching more than two cases.
- Keep one top-level public type per file where practical; file name matches
  the primary declaration.

### Naming

- `PascalCase` for classes, interfaces, objects and type parameters.
- `camelCase` for functions, properties and locals.
- `UPPER_SNAKE_CASE` for `const val`.
- Packages are lowercase, no underscores, and mirror the directory structure.

### Nullability and errors

- Do not add `!!`. Prefer `?: return`, `requireNotNull`, `checkNotNull`.
- Do not let Java platform types leak into the domain: declare explicit
  nullable/non-null types at interop boundaries.
- User-facing SQL failures throw `SqlException`, with `position` when the
  lexer/parser knows where the error is.
- Use `require`/`check`/`error` for programmer errors and invariants.
  Use `SqlException` for input the user can fix.
- Never swallow exceptions. In telemetry spans, record and rethrow.

### Visibility and API

- `private` by default; widen only when needed.
- Public API lives in `api/`. Keep it small and stable.
- Do not add a dependency for something the standard library already does.
- Suppress a detekt/compiler rule only with a short comment explaining why,
  as in `Catalog.Table` and `Telemetry.span`.

## Kotlin language features

The project tracks the current Kotlin release (pinned in `build.gradle.kts`).
Keep `languageVersion` and `apiVersion` on the same version when configuring
them.

### Core language

- `sealed interface`/`sealed class` hierarchies with exhaustive `when`
- `data class`, `data object`, `enum class` (`entries`, not `values()`)
- extension functions/properties, operator overloading, default and named
  arguments, lambdas and higher-order functions, `inline`/`reified`
- null safety (`?.`, `?:`, smart casts, `is`/`as?`) over `!!`
- ranges and progressions, including the open-ended `..<` operator
- generic variance (`in`/`out`), `where` constraints, and definitely
  non-nullable types (`T & Any`) at interop boundaries
- `by` delegation for properties and interfaces
- `suspend` functions and structured concurrency where concurrency is needed

### Newer stable features worth using when they fit

- Context parameters (2.4): use for cross-cutting context, e.g.
  `context(row: RowContext) fun Expression.evaluate(): Value` instead of
  threading the same parameter through every call.
- Guard conditions in `when` (2.2) and non-local `break`/`continue` in inline
  lambdas (2.2).
- Nested type aliases (2.3) and explicit backing fields (2.4).
- Name-based destructuring (2.5): `val (x, y)` stays positional;
  `(val y, val x)` destructures by name. Prefer it when a type has several
  properties and the positional order is not obvious (`Token`, `Row`,
  `Column`, AST nodes).
- Unused return value checker (2.5): when a result is intentionally
  discarded, write `_ = call()` instead of suppressing the warning.
- Improved compile-time constants (2.5): use `const val` where the initializer
  qualifies.
- `@IntroducedAt` (2.5): only for Java-facing APIs that evolve over time.

Use with care:

- Single-property `value class` is stable, but measure before replacing
  existing wrapper types with it.
- `@SubclassOptInRequired`: only when subclassing must be explicitly opted
  into.

### Pre-stable: do not use in production

Unless there is an explicit, reviewed reason and an opt-in at the use site:

- Full value classes (Alpha)
- Companion blocks and extensions (Experimental)
- Strict equality for structural classes (Experimental)
- Collection literals (Experimental)
- Context-sensitive resolution (Experimental)
- Exposing boxed inline value classes on JVM (Experimental)
- Common atomics and atomic arrays (Experimental)
- KMP Kotlin-to-Java direct actualization (Experimental)
- Unicode `CodePoint` APIs (Experimental)

Context receivers are revoked; use context parameters instead.

Platform scope: this is a JVM-only project. Do not add Kotlin Multiplatform,
JS, Wasm or Native targets. The Kotlin compiler must run on JDK 17 or newer,
and there is no need to target Java 28 bytecode.

## Testing

- Write Kotest `FunSpec` specs in `test/`, mirroring the package under test.
- Test names describe behavior ("rejects a duplicate table"), not method names.
- Assert exact error messages when the message is part of the contract; the
  existing specs do this.
- For telemetry, build the SDK with `InMemorySpanExporter`/`InMemoryMetricReader`
  as in `TelemetrySpec`; never require a real OTLP backend.
- Cover both success and failure paths for parser/executor changes.

## Done checklist

- `./gradlew compileKotlin` clean under `-Werror`
- `./gradlew test` green
- `./gradlew ktlintCheck` and `./gradlew detekt` clean
- No new `!!`, no unexplained suppressions
- No new upward dependencies or package cycles
- No commits or pushes unless the user asks
- Update this file when a convention changes
