package me.zdziszkee.database.tools

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs the JetBrains Kotlin LSP (the engine behind Zed's Kotlin extension) over
 * stdio and reports the diagnostics it publishes for this project's Kotlin
 * sources. IDE-only inspections such as `DestructuringDeclaration` are not
 * covered by ktlint, detekt or the Kotlin compiler, so this check fills that gap.
 *
 * Usage: `lsp-check/build/install/lsp-check/bin/lsp-check [--root DIR] [--server INTELLIJ_SERVER]
 * [--timeout SECONDS] [--quiet SECONDS] [--include-tests]`
 *
 * The server defaults to `$KOTLIN_LSP`, then to the newest Zed Kotlin extension
 * install, then to an `intellij-server` executable on `PATH`.
 */
fun main(args: Array<String>) {
    val options = Options.parse(args)
    val root = options.root.canonicalFile
    val server = options.server ?: findKotlinLsp()
    if (server == null || !server.isFile) {
        System.err.println(
            "Kotlin LSP not found. Set KOTLIN_LSP to the intellij-server binary " +
                "(e.g. from the Zed Kotlin extension) or pass --server.",
        )
        exitProcess(2)
    }
    val files = kotlinSources(root, options.includeTests)
    if (files.isEmpty()) {
        println("No Kotlin sources under ${root.path}")
        return
    }

    println("Checking ${files.size} Kotlin files with ${server.path}")
    val findings = LspSession(server, root, options).run(files)
    report(root, findings)
}

private fun report(
    root: File,
    findings: List<Finding>,
) {
    val rootPrefix = root.path + File.separator
    val projectFindings =
        findings
            .filter { it.file.startsWith(rootPrefix) }
            .sortedWith(compareBy({ it.file }, { it.line }, { it.column }))
    for (finding in projectFindings) {
        val severity = severityName(finding.severity)
        println("${finding.file}:${finding.line}:${finding.column}: $severity: ${finding.message} [${finding.source}]")
    }
    val errors = projectFindings.count { it.severity == SEVERITY_ERROR }
    val warnings = projectFindings.count { it.severity == SEVERITY_WARNING }
    val others = projectFindings.size - errors - warnings
    println("Kotlin LSP: $errors error(s), $warnings warning(s), $others info/hint(s)")
    if (errors + warnings > 0) exitProcess(1)
}

private const val SEVERITY_ERROR = 1
private const val SEVERITY_WARNING = 2
private const val SEVERITY_INFORMATION = 3

private const val JSON_RPC = "jsonrpc"
private const val METHOD = "method"
private const val PARAMS = "params"
private const val RESULT = "result"
private const val ID = "id"
private const val URI_KEY = "uri"
private const val TEXT_DOCUMENT = "textDocument"
private const val MESSAGE = "message"
private const val INITIALIZE_ID = 1

private fun severityName(severity: Int): String =
    when (severity) {
        SEVERITY_ERROR -> "ERROR"
        SEVERITY_WARNING -> "WARNING"
        SEVERITY_INFORMATION -> "INFO"
        else -> "HINT"
    }

private data class Finding(
    val file: String,
    val line: Int,
    val column: Int,
    val severity: Int,
    val message: String,
    val source: String,
)

private data class Options(
    val root: File,
    val server: File?,
    val timeoutSeconds: Int,
    val quietSeconds: Int,
    val includeTests: Boolean,
) {
    companion object {
        fun parse(args: Array<String>): Options {
            var root = File(".")
            var server = System.getenv("KOTLIN_LSP")?.takeIf { it.isNotBlank() }?.let(::File)
            var timeout = System.getenv("KOTLIN_LSP_TIMEOUT")?.toIntOrNull() ?: 300
            var quiet = 15
            var includeTests = false
            var index = 0
            while (index < args.size) {
                when (val arg = args[index]) {
                    "--root" -> {
                        root = File(args[++index])
                    }

                    "--server" -> {
                        server = File(args[++index])
                    }

                    "--timeout" -> {
                        timeout = args[++index].toInt()
                    }

                    "--quiet" -> {
                        quiet = args[++index].toInt()
                    }

                    "--include-tests" -> {
                        includeTests = true
                    }

                    else -> {
                        require(!arg.startsWith("--")) { "Unknown option: $arg" }
                        root = File(arg)
                    }
                }
                index++
            }
            return Options(root, server, timeout, quiet, includeTests)
        }
    }
}

private fun findKotlinLsp(): File? {
    val home = File(System.getProperty("user.home"))
    val zedExtensions = File(home, ".local/share/zed/extensions/work/kotlin")
    val fromZed =
        (zedExtensions.listFiles() ?: emptyArray())
            .flatMap { it.listFiles()?.toList() ?: emptyList() }
            .map { it.resolve("bin/intellij-server") }
            .filter { it.isFile }
            .maxByOrNull { it.lastModified() }
    if (fromZed != null) return fromZed
    return System
        .getenv("PATH")
        .orEmpty()
        .split(File.pathSeparator)
        .map { File(it, "intellij-server") }
        .firstOrNull { it.isFile && it.canExecute() }
}

private fun kotlinSources(
    root: File,
    includeTests: Boolean,
): List<File> {
    val skipped = setOf("build", ".gradle", ".kotlin", ".git", ".idea", ".bsp", ".kotlin-lsp", "node_modules")
    val testPrefix = File(root, "test").path + File.separator
    return root
        .walkTopDown()
        .onEnter { it.name !in skipped }
        .filter { it.isFile && it.extension == "kt" }
        .filter { includeTests || !it.path.startsWith(testPrefix) }
        .sortedBy { it.path }
        .toList()
}

private class LspSession(
    private val server: File,
    private val root: File,
    private val options: Options,
) {
    fun run(files: List<File>): List<Finding> {
        val process =
            ProcessBuilder(server.absolutePath, "--stdio")
                .directory(root)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        val finished = CountDownLatch(1)
        startWatchdog(process, finished)
        try {
            return speak(process, files)
        } finally {
            finished.countDown()
            process.destroyForcibly()
        }
    }

    private fun startWatchdog(
        process: Process,
        finished: CountDownLatch,
    ) {
        val watchdog =
            Thread {
                if (!finished.await(options.timeoutSeconds.toLong(), TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                }
            }
        watchdog.isDaemon = true
        watchdog.start()
    }

    private fun speak(
        process: Process,
        files: List<File>,
    ): List<Finding> {
        val input = BufferedInputStream(process.inputStream)
        val output = process.outputStream
        send(output, request(INITIALIZE_ID, "initialize", initializeParams()))
        val session = Session(files)
        pump(input, output, session)
        shutdown(output, process)
        return session.findings()
    }

    private fun pump(
        input: InputStream,
        output: OutputStream,
        session: Session,
    ) {
        val quietNanos = TimeUnit.SECONDS.toNanos(options.quietSeconds.toLong())
        while (true) {
            val message = readMessage(input) ?: return
            session.handle(message, output)
            if (session.isSettled(quietNanos)) return
        }
    }

    private fun shutdown(
        output: OutputStream,
        process: Process,
    ) {
        try {
            send(output, request(999, "shutdown", null))
            send(output, notification("exit", null))
            process.waitFor(5, TimeUnit.SECONDS)
        } catch (_: IOException) {
            // The server already exited (for example after the watchdog killed it).
        }
    }

    private fun initializeParams(): JsonObject {
        val rootUri = root.toURI().toString()
        val textDocument =
            JsonObject().apply {
                add("publishDiagnostics", JsonObject().apply { addProperty("relatedInformation", true) })
                add("synchronization", JsonObject().apply { addProperty("didSave", true) })
            }
        val workspace =
            JsonObject().apply {
                addProperty("configuration", true)
                addProperty("workspaceFolders", true)
            }
        val capabilities =
            JsonObject().apply {
                add(TEXT_DOCUMENT, textDocument)
                add("workspace", workspace)
                add("window", JsonObject().apply { addProperty("workDoneProgress", true) })
            }
        return JsonObject().apply {
            addProperty("processId", ProcessHandle.current().pid())
            add(
                "clientInfo",
                JsonObject().apply {
                    addProperty("name", "subq-lsp-check")
                    addProperty("version", "1.0")
                },
            )
            addProperty("rootUri", rootUri)
            add("workspaceFolders", workspaceFolders())
            add("capabilities", capabilities)
            add("initializationOptions", JsonObject())
        }
    }

    private fun workspaceFolders(): JsonArray =
        JsonArray().apply {
            add(
                JsonObject().apply {
                    addProperty(URI_KEY, root.toURI().toString())
                    addProperty("name", root.name)
                },
            )
        }

    private inner class Session(
        private val files: List<File>,
    ) {
        private val opened = files.map { it.toURI().toString() }.toSet()
        private val diagnostics = LinkedHashMap<String, List<Diagnostic>>()
        private var initialized = false
        private var lastActivity = System.nanoTime()

        fun handle(
            message: JsonObject,
            output: OutputStream,
        ) {
            val method = message.string(METHOD)
            val id = message.get(ID)?.takeIf { !it.isJsonNull }
            when {
                id != null && method != null -> respondToServerRequest(output, id, method, message.get(PARAMS))
                id != null && !initialized && id.isNumber(INITIALIZE_ID) && message.has(RESULT) -> initialize(output)
                method == "textDocument/publishDiagnostics" -> recordDiagnostics(message)
                method == "window/showMessage" -> showMessage(message)
            }
        }

        fun isSettled(quietNanos: Long): Boolean {
            val allReported = diagnostics.keys.containsAll(opened)
            val quiet = System.nanoTime() - lastActivity > quietNanos
            return initialized && allReported && quiet
        }

        fun findings(): List<Finding> =
            diagnostics.entries.flatMap { [documentUri, entries] ->
                val file = runCatching { File(URI(documentUri)) }.getOrNull()
                if (file == null) {
                    emptyList()
                } else {
                    entries.map { Finding(file.path, it.line, it.column, it.severity, it.message, it.source) }
                }
            }

        private fun initialize(output: OutputStream) {
            initialized = true
            send(output, notification("initialized", JsonObject()))
            for (file in files) {
                send(output, notification("textDocument/didOpen", didOpenParams(file)))
            }
            lastActivity = System.nanoTime()
        }

        private fun recordDiagnostics(message: JsonObject) {
            val params = message.obj(PARAMS) ?: return
            val documentUri = params.string(URI_KEY) ?: return
            diagnostics[documentUri] = parseDiagnostics(params.arr("diagnostics"))
            lastActivity = System.nanoTime()
        }

        private fun showMessage(message: JsonObject) {
            message.obj(PARAMS)?.string(MESSAGE)?.let { System.err.println("kotlin-lsp: $it") }
        }

        private fun didOpenParams(file: File): JsonObject {
            val document =
                JsonObject().apply {
                    addProperty(URI_KEY, file.toURI().toString())
                    addProperty("languageId", "kotlin")
                    addProperty("version", 1)
                    addProperty("text", file.readText())
                }
            return JsonObject().apply { add(TEXT_DOCUMENT, document) }
        }

        private fun respondToServerRequest(
            output: OutputStream,
            id: JsonElement,
            method: String,
            params: JsonElement?,
        ) {
            val result =
                when (method) {
                    "workspace/configuration" -> {
                        val count = (params as? JsonObject)?.arr("items")?.size() ?: 0
                        JsonArray().apply { repeat(count) { add(JsonNull.INSTANCE) } }
                    }

                    "workspace/workspaceFolders" -> {
                        workspaceFolders()
                    }

                    else -> {
                        JsonNull.INSTANCE
                    }
                }
            val response =
                JsonObject().apply {
                    addProperty(JSON_RPC, "2.0")
                    add(ID, id)
                    add(RESULT, result)
                }
            send(output, response)
        }
    }
}

private data class Diagnostic(
    val line: Int,
    val column: Int,
    val severity: Int,
    val message: String,
    val source: String,
)

private fun parseDiagnostics(array: JsonArray?): List<Diagnostic> {
    val diagnostics = mutableListOf<Diagnostic>()
    for (element in array?.toList() ?: emptyList()) {
        val obj = element as? JsonObject
        val start = obj?.obj("range")?.obj("start")
        if (obj != null && start != null) {
            diagnostics +=
                Diagnostic(
                    line = (start.int("line") ?: 0) + 1,
                    column = (start.int("character") ?: 0) + 1,
                    severity = obj.int("severity") ?: 4,
                    message = obj.string(MESSAGE).orEmpty(),
                    source = obj.string("source") ?: obj.get("code")?.takeIf { it.isJsonPrimitive }?.asString ?: "kotlin-lsp",
                )
        }
    }
    return diagnostics
}

private fun JsonElement.isNumber(expected: Int): Boolean = isJsonPrimitive && asJsonPrimitive.isNumber && asInt == expected

private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.arr(name: String): JsonArray? = get(name)?.takeIf { it.isJsonArray }?.asJsonArray

private fun JsonObject.string(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

private fun JsonObject.int(name: String): Int? = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

private fun request(
    id: Int,
    method: String,
    params: JsonElement?,
): JsonObject =
    JsonObject().apply {
        addProperty(JSON_RPC, "2.0")
        addProperty(ID, id)
        addProperty(METHOD, method)
        if (params != null) add(PARAMS, params)
    }

private fun notification(
    method: String,
    params: JsonElement?,
): JsonObject =
    JsonObject().apply {
        addProperty(JSON_RPC, "2.0")
        addProperty(METHOD, method)
        if (params != null) add(PARAMS, params)
    }

private fun send(
    output: OutputStream,
    message: JsonObject,
) {
    val body = message.toString().toByteArray(Charsets.UTF_8)
    val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
    synchronized(output) {
        output.write(header)
        output.write(body)
        output.flush()
    }
}

private fun readMessage(input: InputStream): JsonObject? {
    var contentLength = -1
    var line = readAsciiLine(input)
    while (!line.isNullOrEmpty()) {
        val separator = line.indexOf(':')
        if (separator >= 0) {
            val name = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim()
            if (name.equals("Content-Length", ignoreCase = true)) contentLength = value.toInt()
        }
        line = readAsciiLine(input)
    }
    if (line == null || contentLength < 0) return null
    val body = ByteArray(contentLength)
    var read = 0
    while (read < contentLength) {
        val count = input.read(body, read, contentLength - read)
        if (count < 0) return null
        read += count
    }
    return JsonParser.parseString(String(body, Charsets.UTF_8)).takeIf { it.isJsonObject }?.asJsonObject
}

private fun readAsciiLine(input: InputStream): String? {
    val line = StringBuilder()
    while (true) {
        val byte = input.read()
        if (byte < 0) return if (line.isEmpty()) null else line.toString()
        if (byte == '\n'.code) return line.toString().trimEnd('\r')
        line.append(byte.toChar())
    }
}
