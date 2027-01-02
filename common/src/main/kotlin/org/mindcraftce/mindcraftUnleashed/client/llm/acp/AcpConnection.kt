package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolBridge
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.bool
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class AcpRequestException(val code: Int, message: String, val data: JsonElement?) :
    RuntimeException(message)

// one acp subprocess over newline-delimited json-rpc 2.0 stdio
class AcpConnection private constructor(private val spec: Spec) {

    data class Spec(
        val command: List<String>,
        val env: Map<String, String>,
        val autoApprove: Boolean,
        // process per lane so long turns don't block other roles
        val lane: String = "main",
        val jail: AcpJail? = null,
    ) {
        init {
            require(command.isNotEmpty()) { "ACP command must not be empty" }
        }
        val display: String get() = command.joinToString(" ")
    }

    private class PendingRequest(
        val deferred: CompletableDeferred<JsonElement>,
        val onAbandoned: ((JsonElement) -> Unit)? = null,
        val ignoreResponse: Boolean = false,
        val method: String = "",
    ) {
        var abandoned: Boolean = false
        var resolved: Boolean = false
        var result: JsonElement? = null
    }

    private val logger = LoggerFactory.getLogger("MindcraftACP")
    private val startLock = Mutex()
    private val processLock = Any()
    @Volatile private var process: Process? = null
    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var closed = false
    private val writeLock = Any()

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, PendingRequest>()

    private val sessionListeners = ConcurrentHashMap<String, (JsonObject) -> Unit>()

    @Volatile var authenticated = false
    @Volatile private var sessionCloseUnsupported = false

    // bumped on every restart
    @Volatile var generation = 0L
        private set

    @Volatile var agentInfo: JsonObject? = null
        private set

    fun supportsImageInput(): Boolean =
        agentInfo?.obj("agentCapabilities")?.obj("promptCapabilities")?.bool("image") == true

    fun supportsSessionClose(): Boolean {
        val close = agentInfo?.obj("agentCapabilities")?.obj("sessionCapabilities")?.get("close") ?: return false
        return close !is JsonNull && (close !is JsonPrimitive || close.booleanOrNull != false)
    }

    internal val isAlive: Boolean
        get() = process?.isAlive == true

    fun addSessionListener(sessionId: String, listener: (JsonObject) -> Unit) {
        sessionListeners[sessionId] = listener
    }

    fun removeSessionListener(sessionId: String) {
        sessionListeners.remove(sessionId)
    }

    suspend fun ensureStarted(timeoutMs: Long) {
        if (process?.isAlive == true && agentInfo != null && !closed) return
        startLock.withLock {
            if (process?.isAlive == true && agentInfo != null && !closed) return
            start(timeoutMs)
        }
    }

    private suspend fun start(timeoutMs: Long) {
        if (closed || AcpConnections.shuttingDown) {
            throw IllegalStateException("ACP connection closed")
        }
        detachAndTerminate(expectedProc = null, reason = "ACP agent process restarting", markClosed = false)

        logger.info("Starting ACP agent: ${spec.display} (${spec.lane})")
        authenticated = false
        sessionCloseUnsupported = false
        generation++
        val builder = ProcessBuilder(spec.command)
        // inherited CLAUDECODE trips claude-agent-acp's nested session guard, drop it since the agent has its own stdio (acpEnv can still add it back)
        builder.environment().remove("CLAUDECODE")
        builder.environment().putAll(spec.env)
        val proc = try {
            builder.command(AcpConnections.resolveCommand(spec.command, builder.environment()))
            builder.start()
        } catch (e: Exception) {
            throw IllegalStateException(
                "Failed to launch ACP agent '${spec.display}'. Is it installed and on PATH? (${e.message})", e)
        }
        val aborted = synchronized(processLock) {
            if (closed || AcpConnections.shuttingDown) {
                true
            } else {
                process = proc
                synchronized(writeLock) {
                    writer = proc.outputStream.bufferedWriter()
                }
                false
            }
        }
        if (aborted) {
            val initialDescendants = runCatching { proc.toHandle().descendants().toList().reversed() }.getOrDefault(emptyList())
            runCatching { proc.outputStream.close() }
            terminateProcess(proc, initialDescendants = initialDescendants)
            throw IllegalStateException("ACP connection closed")
        }

        Thread({ readLoop(proc) }, "acp-reader-${spec.command.first()}").apply {
            isDaemon = true
            start()
        }
        Thread({ stderrLoop(proc) }, "acp-stderr-${spec.command.first()}").apply {
            isDaemon = true
            start()
        }

        val result = try {
            withTimeout(timeoutMs) {
                request("initialize", buildJsonObject {
                    put("protocolVersion", 1)
                    putJsonObject("clientCapabilities") {
                        // only advertise fs when there's a jail
                        putJsonObject("fs") {
                            put("readTextFile", spec.jail != null)
                            put("writeTextFile", spec.jail != null)
                        }
                        put("terminal", false)
                    }
                    putJsonObject("clientInfo") {
                        put("name", "mindcraft-unleashed")
                        put("title", "Mindcraft Unleashed")
                        put("version", "1.0")
                    }
                })
            }.jsonObject
        } catch (e: Throwable) {
            detachAndTerminate(expectedProc = proc, reason = "ACP agent initialize failed", markClosed = false)
            throw e
        }
        synchronized(processLock) {
            if (process !== proc || closed || AcpConnections.shuttingDown) {
                throw IllegalStateException("ACP connection closed")
            }
            agentInfo = result
        }
        val name = result.obj("agentInfo")?.str("name") ?: spec.command.first()
        logger.info("ACP agent ready: $name ${result.obj("agentInfo")?.str("version") ?: ""} (${spec.lane}, protocolVersion=${result["protocolVersion"]})")
    }

    suspend fun request(
        method: String,
        params: JsonObject,
        onAbandoned: ((JsonElement) -> Unit)? = null,
    ): JsonElement {
        val id = nextId.getAndIncrement()
        val entry = PendingRequest(CompletableDeferred(), onAbandoned = onAbandoned, method = method)
        pending[id] = entry
        try {
            send {
                put("id", id)
                put("method", method)
                put("params", params)
            }
        } catch (e: Throwable) {
            pending.remove(id, entry)
            throw e
        }
        try {
            return entry.deferred.await()
        } catch (e: Throwable) {
            val lateResult = synchronized(entry) {
                entry.abandoned = true
                if (entry.resolved) {
                    entry.result
                } else {
                    if (entry.onAbandoned == null) pending.remove(id, entry)
                    null
                }
            }
            if (lateResult != null) {
                runCatching { onAbandoned?.invoke(lateResult) }
            }
            throw e
        }
    }

    private fun canCloseSession(expectedGeneration: Long): Boolean =
        !closed && process?.isAlive == true && generation == expectedGeneration &&
            supportsSessionClose() && !sessionCloseUnsupported

    suspend fun closeSession(sessionId: String, expectedGeneration: Long, timeoutMs: Long = SESSION_CLOSE_TIMEOUT_MS) {
        if (AcpConnections.shuttingDown || !canCloseSession(expectedGeneration)) return
        withContext(NonCancellable) {
            try {
                withTimeout(timeoutMs) {
                    request("session/close", buildJsonObject { put("sessionId", sessionId) })
                }
            } catch (e: AcpRequestException) {
                if (e.code == -32601) sessionCloseUnsupported = true
                logger.debug("ACP: session/close {} failed ({}): {}", sessionId, e.code, e.message)
            } catch (e: Exception) {
                logger.debug("ACP: session/close {} failed: {}", sessionId, e.message)
            }
        }
    }

    fun closeSessionAsync(sessionId: String, expectedGeneration: Long) {
        if (!canCloseSession(expectedGeneration)) return
        val id = nextId.getAndIncrement()
        val entry = PendingRequest(CompletableDeferred(), ignoreResponse = true, method = "session/close")
        pending[id] = entry
        try {
            send {
                put("id", id)
                put("method", "session/close")
                put("params", buildJsonObject { put("sessionId", sessionId) })
            }
        } catch (e: Exception) {
            pending.remove(id, entry)
            logger.debug("ACP: failed to send session/close for {}: {}", sessionId, e.message)
        }
    }

    fun notify(method: String, params: JsonObject) = send {
        put("method", method)
        put("params", params)
    }

    private fun send(body: JsonObjectBuilder.() -> Unit) {
        val line = buildJsonObject {
            put("jsonrpc", "2.0")
            body()
        }.toString()
        synchronized(writeLock) {
            val w = writer ?: throw IllegalStateException("ACP connection not started")
            w.write(line)
            w.write("\n")
            w.flush()
        }
    }

    private fun readLoop(proc: Process) {
        try {
            proc.inputStream.bufferedReader().forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                try {
                    dispatch(LenientJson.parseToJsonElement(line).jsonObject)
                } catch (e: Exception) {
                    logger.warn("ACP: undecodable message from agent: ${line.take(300)} (${e.message})")
                }
            }
        } catch (e: Exception) {
            logger.warn("ACP: reader for '${spec.display}' terminated: ${e.message}")
        } finally {
            if (process === proc) {
                failAllPending("ACP agent process exited (${spec.display})")
            }
        }
    }

    private fun stderrLoop(proc: Process) {
        try {
            proc.errorStream.bufferedReader().forEachLine { line ->
                if (line.isNotBlank()) logger.info("[${spec.command.first()}] $line")
            }
        } catch (_: Exception) {
            // readLoop handles the exit
        }
    }

    private fun dispatch(message: JsonObject) {
        val id = (message["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
        val method = message.str("method")
        when {
            method == null && id != null -> {
                val entry = pending.remove(id) ?: run {
                    logger.debug("ACP: response for unknown/abandoned request id=$id")
                    return
                }
                val error = message.obj("error")
                if (entry.ignoreResponse) {
                    if (error != null) {
                        val code = error.int("code") ?: 0
                        if (entry.method == "session/close" && code == -32601) sessionCloseUnsupported = true
                        logger.debug("ACP: {} (id={}) returned error {}: {}", entry.method, id, code, error.str("message"))
                    }
                    return
                }
                if (error != null) {
                    synchronized(entry) { entry.resolved = true }
                    entry.deferred.completeExceptionally(
                        AcpRequestException(error.int("code") ?: 0, error.str("message") ?: "unknown ACP error", error["data"]))
                } else {
                    val res = message["result"] ?: JsonNull
                    val abandoned = synchronized(entry) {
                        entry.resolved = true
                        entry.result = res
                        entry.abandoned
                    }
                    if (abandoned) {
                        runCatching { entry.onAbandoned?.invoke(res) }
                    } else {
                        entry.deferred.complete(res)
                    }
                }
            }
            method != null && id != null -> handleAgentRequest(id, method, message.obj("params"))
            method != null -> handleNotification(method, message.obj("params"))
            else -> logger.warn("ACP: message with neither id nor method: ${message.toString().take(200)}")
        }
    }

    private fun handleNotification(method: String, params: JsonObject?) {
        if (method != "session/update" || params == null) return
        val listener = sessionListeners[params.str("sessionId") ?: return] ?: return
        val update = params.obj("update") ?: return
        try {
            listener(update)
        } catch (e: Exception) {
            logger.warn("ACP: session/update listener failed: ${e.message}")
        }
    }

    private fun handleAgentRequest(id: Long, method: String, params: JsonObject?) {
        when (method) {
            "session/request_permission" -> send {
                put("id", id)
                put("result", permissionAnswer(params))
            }
            "fs/read_text_file", "fs/write_text_file" -> {
                val answer = spec.jail?.let { fileRequest(it, method, params) }
                    ?: Result.failure(IllegalStateException("Method not supported by Mindcraft ACP client: $method"))
                send {
                    put("id", id)
                    answer.fold(
                        onSuccess = { put("result", it) },
                        onFailure = { e ->
                            putJsonObject("error") {
                                put("code", -32000)
                                put("message", e.message ?: "refused")
                            }
                        },
                    )
                }
            }
            else -> send {
                put("id", id)
                putJsonObject("error") {
                    put("code", -32601)
                    put("message", "Method not supported by Mindcraft ACP client: $method")
                }
            }
        }
    }

    private fun permissionAnswer(params: JsonObject?): JsonObject {
        val options = params?.arr("options")?.mapNotNull { it as? JsonObject }.orEmpty()
        val mindcraftTool = isMindcraftToolRequest(params)
        val allowed = mindcraftTool || spec.jail?.let { jailAllows(it, params) } ?: spec.autoApprove
        val wanted = if (allowed) listOf("allow_once", "allow_always")
                     else listOf("reject_once", "reject_always")
        val choice = wanted.firstNotNullOfOrNull { kind -> options.firstOrNull { it.str("kind") == kind } }
        val title = params?.obj("toolCall")?.str("title") ?: "tool call"
        logger.info("ACP: permission request for '$title' -> ${choice?.str("kind") ?: "cancelled"}" +
            if (mindcraftTool) " (mindcraft MCP tool)" else "")
        return buildJsonObject {
            putJsonObject("outcome") {
                if (choice != null) {
                    put("outcome", "selected")
                    put("optionId", choice.str("optionId") ?: "")
                } else {
                    put("outcome", "cancelled")
                }
            }
        }
    }

    private fun jailAllows(jail: AcpJail, params: JsonObject?): Boolean {
        val call = params?.obj("toolCall") ?: return false
        val kind = call.str("kind") ?: return false
        val paths = call.arr("locations")?.mapNotNull { (it as? JsonObject)?.str("path") }.orEmpty().map { Paths.get(it) }
        if (paths.isEmpty()) return kind == "think"
        return when (kind) {
            "read", "search" -> paths.all(jail::canRead)
            "edit", "delete", "move" -> paths.all(jail::canWrite)
            else -> false
        }
    }

    private fun fileRequest(jail: AcpJail, method: String, params: JsonObject?): Result<JsonObject> = runCatching {
        val raw = params?.str("path") ?: throw IllegalArgumentException("path required")
        val path = Paths.get(raw).let { if (it.isAbsolute) it else jail.writeRoot.resolve(it) }
        if (method == "fs/write_text_file") {
            if (!jail.canWrite(path)) throw SecurityException("writing outside the sandbox is refused: $raw (write under ${jail.writeRoot})")
            Files.createDirectories(path.toAbsolutePath().parent)
            Files.writeString(path, params.str("content") ?: "")
            logger.info("ACP jail: wrote {}", jail.writeRoot.relativize(path.toAbsolutePath().normalize()))
            buildJsonObject {}
        } else {
            if (!jail.canRead(path)) throw SecurityException("reading outside the sandbox is refused: $raw")
            if (!Files.isRegularFile(path)) throw IllegalArgumentException("no such file: $raw")
            val lines = Files.readAllLines(path)
            val from = ((params.int("line") ?: 1) - 1).coerceIn(0, lines.size)
            val limit = params.int("limit") ?: lines.size
            buildJsonObject { put("content", lines.drop(from).take(limit).joinToString("\n")) }
        }
    }.onFailure { logger.info("ACP jail: {} {} refused: {}", method, params?.str("path"), it.message) }

    // claude code names mcp tools mcp__mindcraft__<tool>, other agents just show the tool name as title
    private fun isMindcraftToolRequest(params: JsonObject?): Boolean {
        val toolCall = params?.obj("toolCall") ?: return false
        if ("mcp__mindcraft__" in toolCall.toString()) return true
        val title = toolCall.str("title") ?: return false
        return McpToolBridge.isOpenWindowTool(title.removePrefix("mindcraft__").substringBefore(" ").trim())
    }

    private fun failAllPending(reason: String) {
        for (id in pending.keys.toList()) {
            val entry = pending.remove(id) ?: continue
            synchronized(entry) { entry.resolved = true }
            if (!entry.ignoreResponse) {
                entry.deferred.completeExceptionally(IllegalStateException(reason))
            }
        }
    }

    fun close() = close(GRACEFUL_STOP_MS, FORCE_STOP_MS)

    internal fun close(graceMs: Long, forceWaitMs: Long = FORCE_STOP_MS) {
        detachAndTerminate(
            expectedProc = null,
            reason = "ACP connection closed",
            markClosed = true,
            graceMs = graceMs,
            forceWaitMs = forceWaitMs,
        )
    }

    private fun detachAndTerminate(
        expectedProc: Process?,
        reason: String,
        markClosed: Boolean,
        graceMs: Long = GRACEFUL_STOP_MS,
        forceWaitMs: Long = FORCE_STOP_MS,
    ) {
        val proc: Process?
        val w: BufferedWriter?
        synchronized(processLock) {
            if (markClosed) closed = true
            if (expectedProc != null && process !== expectedProc) return
            proc = process
            process = null
            agentInfo = null
            w = synchronized(writeLock) {
                writer.also { writer = null }
            }
        }
        val initialDescendants = proc?.let {
            runCatching { it.toHandle().descendants().toList().reversed() }.getOrDefault(emptyList())
        }.orEmpty()
        failAllPending(reason)
        runCatching { w?.close() }
        proc?.let { terminateProcess(it, graceMs, forceWaitMs, initialDescendants) }
    }

    companion object {
        internal const val SESSION_CLOSE_TIMEOUT_MS = 5_000L
        internal const val GRACEFUL_STOP_MS = 3_000L
        internal const val FORCE_STOP_MS = 2_000L

        internal fun create(spec: Spec) = AcpConnection(spec)

        internal fun terminateProcess(
            proc: Process,
            graceMs: Long = GRACEFUL_STOP_MS,
            forceWaitMs: Long = FORCE_STOP_MS,
            initialDescendants: List<ProcessHandle> = emptyList(),
        ) {
            val handle = proc.toHandle()
            val all = LinkedHashSet<ProcessHandle>()
            // include descendants captured before stdin EOF in case proc exited immediately and reparented children
            all.addAll(initialDescendants)
            runCatching { handle.descendants().toList().reversed() }.getOrDefault(emptyList()).forEach { all.add(it) }
            all.add(handle)

            all.forEach { runCatching { it.destroy() } }
            awaitAllDead(all, graceMs)

            // re-collect any children spawned while shutting down
            if (proc.isAlive) {
                runCatching { handle.descendants().toList().reversed() }.getOrDefault(emptyList()).forEach { all.add(it) }
            }
            val survivors = all.filter { runCatching { it.isAlive }.getOrDefault(false) }
            if (survivors.isNotEmpty()) {
                survivors.forEach { runCatching { it.destroyForcibly() } }
                awaitAllDead(survivors, forceWaitMs)
            }
            runCatching { if (!proc.isAlive) proc.waitFor() }
        }

        private fun awaitAllDead(handles: Collection<ProcessHandle>, timeoutMs: Long) {
            if (timeoutMs <= 0L) return
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            for (h in handles) {
                if (!runCatching { h.isAlive }.getOrDefault(false)) continue
                val remainingNs = deadline - System.nanoTime()
                if (remainingNs <= 0L) break
                try {
                    h.onExit().get(remainingNs, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Exception) {
                    // TimeoutException / ExecutionException / CancellationException: proceed to force-kill
                }
            }
        }
    }
}

object AcpConnections {
    private class Entry(val connection: AcpConnection, var refs: Int = 0)

    private val lock = Any()
    private val entries = HashMap<AcpConnection.Spec, Entry>()

    @Volatile var shuttingDown = false
        private set

    init {
        Runtime.getRuntime().addShutdownHook(Thread({
            shuttingDown = true
            val toClose = synchronized(lock) {
                entries.values.map { it.connection }.also { entries.clear() }
            }
            if (toClose.size == 1) {
                runCatching { toClose[0].close() }
            } else if (toClose.size > 1) {
                val threads = toClose.mapIndexed { i, conn ->
                    Thread({ runCatching { conn.close() } }, "acp-shutdown-$i").apply { start() }
                }
                threads.forEach { runCatching { it.join(AcpConnection.GRACEFUL_STOP_MS + AcpConnection.FORCE_STOP_MS + 1_000L) } }
            }
        }, "acp-shutdown"))
    }

    fun acquire(spec: AcpConnection.Spec): AcpConnection = synchronized(lock) {
        val entry = entries.getOrPut(spec) { Entry(AcpConnection.create(spec)) }
        entry.refs++
        entry.connection
    }

    fun get(spec: AcpConnection.Spec): AcpConnection = acquire(spec)

    fun release(connection: AcpConnection) {
        val shouldClose = synchronized(lock) {
            val it = entries.entries.iterator()
            var close = false
            while (it.hasNext()) {
                val entry = it.next().value
                if (entry.connection === connection) {
                    entry.refs--
                    if (entry.refs <= 0) {
                        it.remove()
                        close = true
                    }
                    break
                }
            }
            close
        }
        if (shouldClose) connection.close()
    }

    internal fun activeConnectionCount(): Int = synchronized(lock) { entries.size }

    fun tokenize(commandLine: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        for (c in commandLine) {
            when {
                quote != null -> if (c == quote) quote = null else current.append(c)
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private val RUNNABLE_WINDOWS_EXTS = setOf(".com", ".exe", ".bat", ".cmd")

    private val isWindows: Boolean
        get() = System.getProperty("os.name", "").lowercase().contains("win")

    private val allowAmbiguousCommands: Boolean
        get() = !"false".equals(System.getProperty("jdk.lang.Process.allowAmbiguousCommands", "true"), ignoreCase = true)

    // on windows, CreateProcess only appends .exe (not PATHEXT) and needs cmd.exe /d /c @ for .cmd/.bat launchers
    internal fun resolveCommand(
        command: List<String>,
        env: Map<String, String>,
        windows: Boolean = isWindows,
        pathSeparator: String = File.pathSeparator,
        allowAmbiguous: Boolean = allowAmbiguousCommands,
    ): List<String> {
        if (!windows || command.isEmpty()) return command
        val path = env.entries.lastOrNull { it.key.equals("PATH", ignoreCase = true) }?.value
        val pathExt = env.entries.lastOrNull { it.key.equals("PATHEXT", ignoreCase = true) }?.value
            ?: if (isWindows) System.getenv("PATHEXT") else null
        val resolved = resolveWindowsExecutable(command.first(), path, pathExt, pathSeparator)?.toString() ?: command.first()
        val args = command.drop(1)
        if (!resolved.endsWith(".cmd", ignoreCase = true) && !resolved.endsWith(".bat", ignoreCase = true)) {
            return listOf(resolved) + args
        }
        val comspec = env.entries.lastOrNull { it.key.equals("ComSpec", ignoreCase = true) }?.value
            ?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
            ?: (if (isWindows) System.getenv("ComSpec")?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() } else null)
            ?: "cmd.exe"
        return listOf(comspec, "/d", "/c", "@", quoteForCmd(resolved, alwaysQuote = true, allowAmbiguous = allowAmbiguous)) +
            args.map { quoteForCmd(it, alwaysQuote = false, allowAmbiguous = allowAmbiguous) }
    }

    private fun resolveWindowsExecutable(cmd: String, path: String?, pathExt: String?, pathSeparator: String): Path? {
        if (cmd.isEmpty()) return null
        val pathext = (pathExt?.takeIf { it.isNotBlank() } ?: ".COM;.EXE;.BAT;.CMD")
            .split(';')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith('.')) it else ".$it" }
            .filter { it in RUNNABLE_WINDOWS_EXTS }
            .distinct()
            .ifEmpty { listOf(".com", ".exe", ".bat", ".cmd") }
        val baseName = cmd.substringAfterLast('/').substringAfterLast('\\')
        val lower = baseName.lowercase()
        val exts = when {
            pathext.any { lower.endsWith(it) } -> listOf("") + pathext
            '.' in baseName -> pathext + listOf("")
            else -> pathext
        }
        if ('/' in cmd || '\\' in cmd || (cmd.length >= 2 && cmd[1] == ':')) {
            for (ext in exts) {
                val f = runCatching { Paths.get(cmd + ext) }.getOrNull() ?: continue
                if (Files.isRegularFile(f)) return f
            }
            return null
        }
        for (dir in splitWindowsPath(path.orEmpty(), pathSeparator)) {
            for (ext in exts) {
                val f = runCatching { Paths.get(dir, cmd + ext) }.getOrNull() ?: continue
                if (Files.isRegularFile(f)) return f
            }
        }
        return null
    }

    private fun splitWindowsPath(path: String, pathSeparator: String): List<String> {
        if (pathSeparator.length != 1) return path.split(pathSeparator).map { it.trim().removeSurrounding("\"") }.filter { it.isNotBlank() }
        val sep = pathSeparator[0]
        val dirs = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (c in path) {
            when {
                c == '"' -> inQuotes = !inQuotes
                c == sep && !inQuotes -> {
                    val s = cur.toString().trim()
                    if (s.isNotEmpty()) dirs.add(s)
                    cur.clear()
                }
                else -> cur.append(c)
            }
        }
        val last = cur.toString().trim()
        if (last.isNotEmpty()) dirs.add(last)
        return dirs
    }

    internal fun quoteForCmd(arg: String, alwaysQuote: Boolean = false, allowAmbiguous: Boolean = allowAmbiguousCommands): String {
        if (arg.any { it == '\r' || it == '\n' || it == '\u0000' || it == '"' }) {
            throw IllegalArgumentException("Windows .cmd/.bat argument cannot contain quotes, NUL, or newlines")
        }
        if (arg.isEmpty()) return "\"\""
        if (!alwaysQuote && arg.none { it.isWhitespace() || it in "&|<>()^;,=!" }) return arg
        // In VERIFICATION_WIN32_SAFE (allowAmbiguous=false), OpenJDK ProcessImpl doubles trailing backslashes before the
        // closing quote of pre-quoted arguments; in VERIFICATION_LEGACY (default), it copies pre-quoted strings verbatim.
        val trailing = if (allowAmbiguous) arg.takeLastWhile { it == '\\' }.length else 0
        return "\"$arg${"\\".repeat(trailing)}\""
    }
}

