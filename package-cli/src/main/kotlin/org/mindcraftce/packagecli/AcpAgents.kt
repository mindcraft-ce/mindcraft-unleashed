package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.Downloads
import org.mindcraftce.headlessmc.Platform
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

// installs binary acp agents from the registry into agents/ and probes their models and auth
object AcpAgents {
    const val REGISTRY = "https://cdn.agentclientprotocol.com/registry/v1/latest/registry.json"

    fun bin(layout: Layout): Path = layout.home.resolve("agents").resolve("bin")

    internal fun pathEnv(vars: Map<String, String>): String? =
        vars.entries.lastOrNull { it.key.equals("PATH", ignoreCase = true) }?.value

    internal fun pathExtEnv(vars: Map<String, String>): String? =
        vars.entries.lastOrNull { it.key.equals("PATHEXT", ignoreCase = true) }?.value

    internal fun mergeEnv(
        base: Map<String, String>,
        vararg overrides: Map<String, String>,
        windows: Boolean = Platform.current().windows,
    ): Map<String, String> {
        if (!windows) {
            val out = LinkedHashMap(base)
            for (o in overrides) out.putAll(o)
            return out
        }
        val out = LinkedHashMap<String, String>()
        val keysByLower = HashMap<String, String>()
        fun putAllCaseInsensitive(m: Map<String, String>) {
            for ((k, v) in m) {
                val low = k.lowercase()
                val existing = keysByLower[low]
                if (existing != null && existing != k) out.remove(existing)
                keysByLower[low] = k
                out[k] = v
            }
        }
        putAllCaseInsensitive(base)
        for (o in overrides) putAllCaseInsensitive(o)
        return out
    }

    fun pathDirs(layout: Layout, platform: Platform = Platform.current()): List<Path> {
        val agents = layout.home.resolve("agents")
        if (!agents.isDirectory()) return emptyList()
        val own = if (platform.windows) agents.listDirectoryEntries().filter {
            val name = it.fileName.toString()
            it.isDirectory() && name !in setOf("bin", "downloads") && !name.endsWith(".part") && !name.endsWith(".old")
        }.sortedBy { it.fileName.toString() } else emptyList()
        return listOf(bin(layout)).filter { it.isDirectory() } + own
    }

    fun withPath(layout: Layout, vars: Map<String, String>, platform: Platform = Platform.current(), pathSeparator: String = File.pathSeparator): Map<String, String> {
        val dirs = pathDirs(layout, platform)
        if (dirs.isEmpty()) return vars
        val matchingKeys = vars.keys.filter { it.equals("PATH", ignoreCase = true) }
        val key = matchingKeys.lastOrNull() ?: "PATH"
        val old = vars[key].orEmpty()
        val base = if (platform.windows && matchingKeys.size > 1) vars.filterKeys { !it.equals("PATH", ignoreCase = true) } else vars
        return base + (key to (dirs.map { it.toString() } + listOfNotNull(old.ifEmpty { null })).joinToString(pathSeparator))
    }

    fun registryPlatform(p: Platform = Platform.current()): String {
        val os = if (p.os == "macos") "darwin" else p.os
        val arch = when (p.arch) {
            "arm64" -> "aarch64"
            "x64" -> "x86_64"
            else -> p.arch
        }
        return "$os-$arch"
    }

    data class Build(val version: String, val archive: String, val sha256: String, val cmd: String, val args: List<String>)

    fun build(registry: String, agentId: String, platform: String): Build {
        val agents = (PkgJson.parseToJsonElement(registry).jsonObject["agents"] as? JsonArray)
            ?: throw PackageException("the ACP registry has no agent list")
        val agent = agents.mapNotNull { it as? JsonObject }.firstOrNull { (it["id"] as? JsonPrimitive)?.content == agentId }
            ?: throw PackageException("the ACP registry has no agent '$agentId'")
        val b = (agent["distribution"] as? JsonObject)?.get("binary") as? JsonObject
            ?: throw PackageException("$agentId has no binary build in the ACP registry")
        val build = b[platform] as? JsonObject ?: throw PackageException("$agentId has no build for $platform (only ${b.keys.joinToString()})")
        fun s(k: String) = (build[k] as? JsonPrimitive)?.content ?: throw PackageException("$agentId $platform: no $k in the registry")
        return Build(
            version = (agent["version"] as? JsonPrimitive)?.content ?: "unknown",
            archive = s("archive"), sha256 = s("sha256").lowercase(), cmd = s("cmd"),
            args = (build["args"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty(),
        )
    }

    @OptIn(ExperimentalPathApi::class)
    fun install(
        layout: Layout,
        agentId: String,
        launcher: String,
        log: (String) -> Unit,
        fetch: (String) -> String = ::get,
        platform: Platform = Platform.current(),
    ): String {
        if (agentId.isBlank() || '/' in agentId || '\\' in agentId || agentId == "." || agentId == ".." ||
            agentId.any { it == '\r' || it == '\n' || it == '\u0000' }
        ) {
            throw PackageException("invalid agent id '$agentId'")
        }
        log("Reading the ACP registry ($REGISTRY)")
        val regPlatform = registryPlatform(platform)
        val b = build(fetch(REGISTRY), agentId, regPlatform)
        if (!b.archive.startsWith("https://")) throw PackageException("$agentId: the registry's download is not https (${b.archive})")
        val relCmd = relativeCmd(b.cmd)
        val relPath = runCatching { Path.of(relCmd) }.getOrNull()
        if (relCmd.isEmpty() || relPath == null || relPath.isAbsolute || Regex("^[A-Za-z]:").containsMatchIn(relCmd) ||
            b.cmd.any { it == '\r' || it == '\n' || it == '\u0000' } || b.args.any { a -> a.any { it == '\r' || it == '\n' || it == '\u0000' } } ||
            (platform.windows && (b.cmd.contains('"') || b.args.any { '"' in it }))
        ) {
            throw PackageException("$agentId: invalid command in registry (${b.cmd})")
        }
        if (launcher.isBlank() || '/' in launcher || '\\' in launcher || launcher == "." || launcher == ".." ||
            launcher.any { it == '\r' || it == '\n' || it == '\u0000' || it == '"' }
        ) {
            throw PackageException("$agentId: invalid launcher name '$launcher'")
        }
        val agents = layout.home.resolve("agents")
        val dir = agents.resolve(agentId).toAbsolutePath().normalize()
        val staging = agents.resolve("$agentId.part").toAbsolutePath().normalize()
        val cmd = staging.resolve(relPath).normalize()
        if (!cmd.startsWith(staging) || cmd == staging) {
            throw PackageException("$agentId: ${b.cmd} escapes the agent folder")
        }
        val downloadName = downloadFileName(b.archive, relCmd, agentId)
        val archiveKind = isArchive(downloadName)
        if (!archiveKind && !isPlainExecutable(downloadName, cmd.fileName.toString())) {
            throw PackageException("$agentId: unsupported download format ($downloadName)")
        }
        log("$agentId ${b.version} for $regPlatform: ${b.archive}")
        val archive = Downloads.verified(b.archive, b.sha256, agents.resolve("downloads").resolve(downloadName), log)
        log("sha256 matches the registry")
        // a tar can hold links, the path version deletes the link and not what it points to
        staging.deleteRecursively()
        staging.createDirectories()
        try {
            if (archiveKind) {
                Temurin.unpack(archive, staging)
            } else {
                cmd.parent.createDirectories()
                Files.copy(archive, cmd)
            }
            if (!cmd.startsWith(staging) || !cmd.isRegularFile() || !cmd.toRealPath().startsWith(staging.toRealPath())) {
                throw PackageException("$agentId: ${b.cmd} is not in the download")
            }
            // zip entries lose exec bits and the agent runs helper binaries inside its dir
            Files.walk(staging).use { files -> files.filter { it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }.forEach { it.toFile().setExecutable(true) } }
            staging.resolve("VERSION").writeText(b.version + "\n")
            replaceDir(staging, dir, agents.resolve("$agentId.old").toAbsolutePath().normalize(), agentId)
        } catch (e: Exception) {
            runCatching { staging.deleteRecursively() }
            throw e
        }
        val exe = dir.resolve(relPath).normalize()
        val bin = bin(layout).toAbsolutePath().normalize().createDirectories()
        val script = writeLauncher(bin, launcher, agentId, b.version, exe, b.args, platform)
        log("Installed $agentId ${b.version}: ${script.fileName} runs $exe")
        // downloads are a few hundred mb, drop the archive once unpacked (ignore transient locks on windows)
        runCatching { Files.deleteIfExists(archive) }
        return b.version
    }

    private fun relativeCmd(cmd: String): String {
        var rel = cmd.trim().replace('\\', '/')
        while (rel.startsWith("./")) rel = rel.removePrefix("./")
        return rel
    }

    private fun sanitizeFileName(raw: String): String? {
        val cleaned = raw.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trim().trimEnd('.')
        return cleaned.takeIf { it.isNotBlank() && it != "." && it != ".." }
    }

    private fun downloadFileName(url: String, relCmd: String, agentId: String): String {
        val fromUrl = runCatching { URI.create(url).path }.getOrNull()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.let(::sanitizeFileName)
        if (fromUrl != null) return fromUrl
        return sanitizeFileName(relCmd.substringAfterLast('/')) ?: "${sanitizeFileName(agentId) ?: "agent"}.bin"
    }

    internal fun isArchive(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".zip") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ||
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") ||
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") || lower.endsWith(".tar")
    }

    internal fun isPlainExecutable(archiveName: String, cmdName: String): Boolean {
        val lower = archiveName.lowercase()
        if (lower.endsWith(".exe")) return true
        val unsupported = listOf(".msi", ".dmg", ".pkg", ".deb", ".rpm", ".appimage", ".7z", ".rar", ".cab", ".gz", ".bz2", ".xz", ".zst")
        if (unsupported.any { lower.endsWith(it) }) return false
        if (archiveName.equals(cmdName, ignoreCase = true) || '.' !in archiveName) return true
        // versioned raw Unix binaries (e.g. agent-v1.6.2-linux-x64) have dots in the version rather than a file extension
        val tail = lower.substringAfterLast('.')
        return tail.any { it == '-' || it == '_' }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun replaceDir(staging: Path, dir: Path, backup: Path, agentId: String) {
        try {
            backup.deleteRecursively()
            val hadOld = Files.exists(dir, LinkOption.NOFOLLOW_LINKS)
            if (hadOld) moveWithRetry(dir, backup)
            try {
                moveWithRetry(staging, dir)
            } catch (e: Exception) {
                if (hadOld && !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching { moveWithRetry(backup, dir) }
                }
                throw e
            }
            if (hadOld) runCatching { backup.deleteRecursively() }
        } catch (e: FileSystemException) {
            throw PackageException("$agentId: could not replace $dir (close any running bots or agents using it and try again): ${e.message}")
        }
    }

    private fun moveWithRetry(from: Path, to: Path) {
        // a virus scanner on windows can hold freshly written files open (AccessDeniedException or ERROR_SHARING_VIOLATION FileSystemException)
        for (attempt in 1..5) {
            try {
                Files.move(from, to)
                return
            } catch (e: FileSystemException) {
                if (e is NoSuchFileException || e is FileAlreadyExistsException || e is DirectoryNotEmptyException || attempt == 5) throw e
                Thread.sleep(1_000L * attempt)
            }
        }
    }

    private val SAFE_CMD_ARG = Regex("^[A-Za-z0-9._:/-]+$")

    internal fun cmdArg(arg: String): String {
        if (arg.any { it == '\r' || it == '\n' || it == '\u0000' || it == '"' }) {
            throw IllegalArgumentException("Windows launcher argument cannot contain quotes, NUL, or newlines")
        }
        if (arg.isNotEmpty() && SAFE_CMD_ARG.matches(arg)) return arg
        val sb = StringBuilder(arg.length + 2)
        sb.append('"')
        var backslashes = 0
        for (c in arg) {
            when (c) {
                '\\' -> {
                    backslashes++
                    sb.append('\\')
                }
                '%' -> {
                    sb.append("%%")
                    backslashes = 0
                }
                else -> {
                    sb.append(c)
                    backslashes = 0
                }
            }
        }
        repeat(backslashes) { sb.append('\\') }
        sb.append('"')
        return sb.toString()
    }

    internal fun writeLauncher(
        bin: Path,
        launcher: String,
        agentId: String,
        version: String,
        exe: Path,
        args: List<String>,
        platform: Platform = Platform.current(),
    ): Path {
        val header = "$agentId $version from the ACP registry, installed by mindcraft".replace(Regex("[\\r\\n]+"), " ")
        if (platform.windows) {
            val name = if (launcher.endsWith(".cmd", ignoreCase = true) || launcher.endsWith(".bat", ignoreCase = true)) launcher else "$launcher.cmd"
            val script = bin.resolve(name)
            val target = runCatching {
                val rel = bin.toAbsolutePath().normalize().relativize(exe.toAbsolutePath().normalize()).toString().replace('/', '\\')
                "\"%~dp0${rel.replace("%", "%%")}\""
            }.getOrElse {
                "\"${exe.toAbsolutePath().normalize().toString().replace("%", "%%")}\""
            }
            val exeName = exe.fileName.toString()
            val invoke = if (exeName.endsWith(".cmd", ignoreCase = true) || exeName.endsWith(".bat", ignoreCase = true)) "call $target" else target
            val parts = (listOf(invoke) + args.map(::cmdArg) + "%*").joinToString(" ")
            writeAtomically(script, "@echo off\r\nsetlocal disabledelayedexpansion\r\nREM $header\r\n$parts\r\n")
            return script
        }
        val script = bin.resolve(launcher)
        val quoted = (listOf(exe.toString()) + args).joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
        writeAtomically(script, "#!/bin/sh\n# $header\nexec $quoted \"\$@\"\n")
        script.toFile().setExecutable(true)
        return script
    }

    private val allowAmbiguousCommands: Boolean
        get() = !"false".equals(System.getProperty("jdk.lang.Process.allowAmbiguousCommands", "true"), ignoreCase = true)

    // on windows, ProcessBuilder/CreateProcess only appends .exe (not PATHEXT) and needs cmd.exe /d /c @ for .cmd/.bat launchers
    internal fun processCommand(
        command: List<String>,
        env: Map<String, String>,
        windows: Boolean = Platform.current().windows,
        pathSeparator: String = File.pathSeparator,
        allowAmbiguous: Boolean = allowAmbiguousCommands,
    ): List<String> {
        if (!windows || command.isEmpty()) return command
        val pathExt = pathExtEnv(env) ?: if (Platform.current().windows) System.getenv("PATHEXT") else null
        val resolved = Checks.which(command.first(), pathEnv(env), windows = true, pathSeparator = pathSeparator, pathExt = pathExt)
            ?.toString() ?: command.first()
        val args = command.drop(1)
        if (!resolved.endsWith(".cmd", ignoreCase = true) && !resolved.endsWith(".bat", ignoreCase = true)) {
            return listOf(resolved) + args
        }
        val comspec = env.entries.lastOrNull { it.key.equals("ComSpec", ignoreCase = true) }?.value
            ?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
            ?: (if (Platform.current().windows) System.getenv("ComSpec")?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() } else null)
            ?: "cmd.exe"
        return listOf(comspec, "/d", "/c", "@", quoteForCmd(resolved, alwaysQuote = true, allowAmbiguous = allowAmbiguous)) +
            args.map { quoteForCmd(it, alwaysQuote = false, allowAmbiguous = allowAmbiguous) }
    }

    internal fun quoteForCmd(arg: String, alwaysQuote: Boolean = false, allowAmbiguous: Boolean = allowAmbiguousCommands): String {
        if (arg.any { it == '\r' || it == '\n' || it == '\u0000' || it == '"' }) {
            throw IllegalArgumentException("Windows .cmd/.bat argument cannot contain quotes, NUL, or newlines")
        }
        if (arg.isEmpty()) return "\"\""
        if (!alwaysQuote && arg.none { it.isWhitespace() || it in "&|<>()^;,=!" }) return arg
        val trailing = if (allowAmbiguous) arg.takeLastWhile { it == '\\' }.length else 0
        return "\"$arg${"\\".repeat(trailing)}\""
    }

    private fun get(url: String): String {
        val res = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()
            .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) throw PackageException("$url answered HTTP ${res.statusCode()}")
        return res.body()
    }

    fun probe(command: List<String>, env: Map<String, String>, authMethod: String?,
              timeoutMs: Long = if (authMethod?.startsWith("oauth") == true || authMethod == "chat-gpt") 300_000 else 60_000): JsonObject {
        val dir = Files.createTempDirectory("mindcraft-acp-probe")
        val proc = ProcessBuilder(processCommand(command, env))
            .directory(dir.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .also {
                it.environment().clear()
                it.environment().putAll(env)
            }
            .start()
        val lines = LinkedBlockingQueue<String>()
        Thread({ runCatching { proc.inputStream.bufferedReader().forEachLine(lines::put) } }, "acp-probe-reader").apply {
            isDaemon = true
            start()
        }
        val out = proc.outputStream.bufferedWriter()
        val deadline = System.currentTimeMillis() + timeoutMs
        var nextId = 0

        fun call(method: String, params: JsonObject): JsonObject {
            val id = ++nextId
            val req = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            out.write(req.toString())
            out.write("\n")
            out.flush()
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0 || !proc.isAlive && lines.isEmpty()) throw PackageException("the agent did not answer $method" + if (!proc.isAlive) " (it exited with ${proc.exitValue()})" else "")
                val line = lines.poll(minOf(left, 250L), TimeUnit.MILLISECONDS) ?: continue
                val msg = runCatching { PkgJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val mid = (msg["id"] as? JsonPrimitive)?.content
                if (msg["method"] != null && mid != null) {
                    // reject agent-initiated callbacks (permissions, files) during probe
                    val reply = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", msg["id"]!!)
                        put(
                            "error",
                            buildJsonObject {
                                put("code", -32601)
                                put("message", "not supported")
                            }
                        )
                    }
                    out.write(reply.toString())
                    out.write("\n")
                    out.flush()
                    continue
                }
                if (mid != id.toString()) continue
                (msg["error"] as? JsonObject)?.let { err ->
                    throw AcpError((err["code"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0, (err["message"] as? JsonPrimitive)?.content ?: "error")
                }
                return msg["result"] as? JsonObject ?: JsonObject(emptyMap())
            }
        }

        try {
            val init = call("initialize", buildJsonObject {
                put("protocolVersion", 1)
                put("clientCapabilities", buildJsonObject {
                    put("fs", buildJsonObject {
                        put("readTextFile", false)
                        put("writeTextFile", false)
                    })
                    put("terminal", false)
                })
                put("clientInfo", buildJsonObject {
                    put("name", "mindcraft")
                    put("version", "probe")
                })
            })
            val methods = (init["authMethods"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val info = (init["agentInfo"] as? JsonObject)
            val newSession = buildJsonObject {
                put("cwd", dir.toString())
                put("mcpServers", JsonArray(emptyList()))
            }
            val session = try {
                call("session/new", newSession)
            } catch (e: AcpError) {
                val ids = methods.mapNotNull { (it["id"] as? JsonPrimitive)?.content }
                val method = authMethod?.ifBlank { null } ?: ids.firstOrNull { Regex("api[-_]?key").containsMatchIn(it) && env.keys.any { k -> k.endsWith("API_KEY") && env[k]!!.isNotBlank() } }
                if (e.code != -32000 || method == null || method !in ids) {
                    return buildJsonObject {
                        put("ok", false)
                        put("error", if (e.code == -32000) "the agent needs a sign-in first" else e.message)
                        put("signIn", e.code == -32000)
                        putMethods(methods)
                        info?.let { put("agent", it) }
                    }
                }
                call("authenticate", buildJsonObject { put("methodId", method) })
                call("session/new", newSession)
            }
            val sid = (session["sessionId"] as? JsonPrimitive)?.content
            var options = (session["configOptions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun option(category: String) = options.firstOrNull { (it["category"] as? JsonPrimitive)?.content == category }
            fun values(o: JsonObject?) = (o?.get("options") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("value") as? JsonPrimitive }.map { it.content }
            val legacy = (session["models"] as? JsonObject)
            val legacyIds = (legacy?.get("availableModels") as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("modelId") as? JsonPrimitive)?.content }
            val modelOption = option("model")
            val models = if (modelOption != null) {
                (modelOption["options"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            } else {
                legacyIds.map { it.substringBefore('[') }.distinct().map {
                    buildJsonObject {
                        put("value", it)
                        put("name", it)
                    }
                }
            }
            val current = (modelOption?.get("currentValue") as? JsonPrimitive)?.content ?: (legacy?.get("currentModelId") as? JsonPrimitive)?.content?.substringBefore('[')
            // effort options can depend on the model (like codex) so probe each model
            val perModel = LinkedHashMap<String, List<String>>()
            fun legacyEfforts(m: String) = legacyIds.filter { it.substringBefore('[') == m }.mapNotNull { Regex("""\[(\w+)]$""").find(it)?.groupValues?.get(1) }
            current?.let { perModel[it] = values(option("thought_level")).ifEmpty { legacyEfforts(it) } }
            for (m in models.mapNotNull { (it["value"] as? JsonPrimitive)?.content }) {
                if (m in perModel) continue
                if (modelOption != null && sid != null) {
                    val req = buildJsonObject {
                        put("sessionId", sid)
                        put("configId", modelOption["id"]!!)
                        put("value", m)
                    }
                    val answer = runCatching { call("session/set_config_option", req) }.getOrNull()
                    (answer?.get("configOptions") as? JsonArray)?.let { u -> options = u.mapNotNull { it as? JsonObject } }
                    perModel[m] = values(option("thought_level")).ifEmpty { legacyEfforts(m) }
                } else perModel[m] = legacyEfforts(m)
            }
            return buildJsonObject {
                put("ok", true)
                put("signedIn", true)
                info?.let { put("agent", it) }
                putMethods(methods)
                put("models", buildJsonArray {
                    models.forEach { o ->
                        addJsonObject {
                            put("value", o["value"]!!)
                            put("name", o["name"] ?: o["value"]!!)
                            o["description"]?.takeIf { it !is JsonNull }?.let { put("description", it) }
                        }
                    }
                })
                current?.let { put("currentModel", it) }
                put("modelEfforts", buildJsonObject { perModel.forEach { (m, e) -> put(m, JsonArray(e.filter { it != "default" }.map(::JsonPrimitive))) } })
                put("efforts", JsonArray(perModel.values.flatten().filter { it != "default" }.distinct().map(::JsonPrimitive)))
            }
        } finally {
            val handle = proc.toHandle()
            val all = LinkedHashSet<ProcessHandle>()
            // snapshot descendants before closing stdin so children aren't lost if proc exits immediately on EOF
            runCatching { handle.descendants().toList().reversed() }.getOrDefault(emptyList()).forEach { all.add(it) }
            all.add(handle)
            runCatching { out.close() }
            runCatching { handle.descendants().toList().reversed() }.getOrDefault(emptyList()).forEach { all.add(it) }
            all.forEach { runCatching { it.destroy() } }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            for (h in all) {
                if (!runCatching { h.isAlive }.getOrDefault(false)) continue
                val left = deadline - System.nanoTime()
                if (left <= 0) break
                try {
                    h.onExit().get(left, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Exception) {
                }
            }
            if (proc.isAlive) {
                runCatching { handle.descendants().toList().reversed() }.getOrDefault(emptyList()).forEach { all.add(it) }
            }
            val survivors = all.filter { runCatching { it.isAlive }.getOrDefault(false) }
            if (survivors.isNotEmpty()) {
                survivors.forEach { runCatching { it.destroyForcibly() } }
                val forceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                for (h in survivors) {
                    if (!runCatching { h.isAlive }.getOrDefault(false)) continue
                    val left = forceDeadline - System.nanoTime()
                    if (left <= 0) break
                    try {
                        h.onExit().get(left, TimeUnit.NANOSECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    } catch (_: Exception) {
                    }
                }
            }
            runCatching { if (!proc.isAlive) proc.waitFor() }
            dir.toFile().deleteRecursively()
        }
    }

    fun signedIn(providerId: String, env: Map<String, String>): Boolean? {
        val path = pathEnv(env)
        val pathExt = pathExtEnv(env)
        fun run(vararg cmd: String): Pair<Int, String>? {
            val exe = Checks.which(cmd[0], path, pathExt = pathExt) ?: return null
            return runCatching {
                val p = ProcessBuilder(processCommand(listOf(exe.toString()) + cmd.drop(1), env))
                    .redirectErrorStream(true)
                    .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
                    .also {
                        it.environment().clear()
                        it.environment().putAll(env)
                    }
                    .start()
                val out = p.inputStream.bufferedReader().readText()
                if (!p.waitFor(20, TimeUnit.SECONDS)) {
                    runCatching { p.toHandle().descendants().toList().reversed() }.getOrDefault(emptyList())
                        .forEach { runCatching { it.destroyForcibly() } }
                    p.destroyForcibly()
                    return null
                }
                p.exitValue() to out
            }.getOrNull()
        }
        return when (providerId) {
            "claude-code" -> run("claude", "auth", "status", "--json")?.let { (_, out) ->
                runCatching { ((PkgJson.parseToJsonElement(out.substring(out.indexOf('{'))) as JsonObject)["loggedIn"] as JsonPrimitive).content.toBoolean() }.getOrNull()
            }
            "codex" -> run("codex", "login", "status")?.let { (code, out) -> code == 0 && "logged in" in out.lowercase() }
            else -> null
        }
    }

    private fun JsonObjectBuilder.putMethods(methods: List<JsonObject>) = put("authMethods", buildJsonArray {
        methods.forEach { m ->
            addJsonObject {
                put("id", m["id"]!!)
                put("name", m["name"] ?: m["id"]!!)
                m["description"]?.let { put("description", it) }
            }
        }
    })

    class AcpError(val code: Int, message: String) : Exception(message)

    fun tokenize(commandLine: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quoted = false
        for (c in commandLine.trim()) when {
            c == '"' -> quoted = !quoted
            c.isWhitespace() && !quoted -> {
                if (cur.isNotEmpty()) {
                    out += cur.toString()
                    cur.clear()
                }
            }
            else -> cur.append(c)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
