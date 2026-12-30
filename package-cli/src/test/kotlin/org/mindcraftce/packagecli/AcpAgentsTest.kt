package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.Platform
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

class AcpAgentsTest {
    @TempDir lateinit var tmp: Path

    private val registry = """{"version": "1", "agents": [
        {"id": "antigravity-acp", "version": "1.4.5", "distribution": {"binary": {
            "linux-x86_64": {"archive": "https://dl.google.com/a-linux.zip", "cmd": "./agy_acp_server.par", "args": ["--uid="], "sha256": "ABC"},
            "windows-x86_64": {"archive": "https://dl.google.com/a-win.zip", "cmd": "./agy_acp_server.exe", "sha256": "def"}}}},
        {"id": "claude-acp", "version": "0.99.1", "distribution": {"npx": {"package": "@agentclientprotocol/claude-agent-acp@0.99.1"}}}]}"""

    @Test
    fun readsRegistryBuildAndPlatformArgs() {
        val build = AcpAgents.build(registry, "antigravity-acp", "linux-x86_64")
        assertEquals("1.4.5", build.version)
        assertEquals("abc", build.sha256)
        assertEquals("./agy_acp_server.par", build.cmd)
        assertEquals(listOf("--uid="), build.args)
        assertEquals(emptyList<String>(), AcpAgents.build(registry, "antigravity-acp", "windows-x86_64").args)
        assertTrue(assertThrows<PackageException> { AcpAgents.build(registry, "antigravity-acp", "darwin-aarch64") }.message!!.contains("no build"))
        assertTrue(assertThrows<PackageException> { AcpAgents.build(registry, "claude-acp", "linux-x86_64") }.message!!.contains("no binary"))
        assertEquals("darwin-aarch64", AcpAgents.registryPlatform(Platform("macos", "arm64")))
        assertEquals("linux-x86_64", AcpAgents.registryPlatform(Platform("linux", "x64")))
    }

    @Test
    fun prependsAgentBinToPath() {
        val layout = Layout(tmp)
        assertEquals(mapOf("PATH" to "/usr/bin"), AcpAgents.withPath(layout, mapOf("PATH" to "/usr/bin")))
        AcpAgents.bin(layout).createDirectories()
        val path = AcpAgents.withPath(layout, mapOf("Path" to "/usr/bin"))["Path"]!!
        assertEquals(AcpAgents.bin(layout).toString(), path.split(File.pathSeparator).first())
        assertTrue(path.endsWith("/usr/bin"))
    }

    // the archive is already in agents/downloads, so nothing is fetched
    private fun installFrom(
        archive: Path,
        cmd: String,
        args: List<String> = emptyList(),
        agentId: String = "agent",
        launcher: String = "run_agent",
        platform: Platform = Platform.current(),
        home: Path = tmp.resolve("home"),
    ): Layout {
        val layout = Layout(home)
        val downloads = layout.home.resolve("agents/downloads").createDirectories()
        Files.copy(archive, downloads.resolve(archive.fileName), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        val argsJson = if (args.isEmpty()) "" else ", \"args\": [${args.joinToString { "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\"" }}]"
        val json = """{"agents": [{"id": "$agentId", "version": "2", "distribution": {"binary": {"${AcpAgents.registryPlatform(platform)}":
            {"archive": "https://example.invalid/${archive.fileName}", "cmd": "$cmd", "sha256": "$sha"$argsJson}}}}]}"""
        AcpAgents.install(layout, agentId, launcher, {}, { json }, platform)
        return layout
    }

    @Test
    fun installsTarGzAgents() {
        val src = tmp.resolve("src").createDirectories()
        src.resolve("antigravity").writeText("binary")
        val archive = tmp.resolve("cli.tar.gz")
        assertEquals(0, ProcessBuilder("tar", "-czf", archive.toString(), "-C", src.toString(), "antigravity").start().waitFor())
        val dir = installFrom(archive, "./antigravity").home.resolve("agents/agent")
        assertEquals("binary", dir.resolve("antigravity").readText())
        assertTrue(Files.isExecutable(dir.resolve("antigravity")))
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun linksInAnArchiveDoNotReachOutsideFiles() {
        val outside = tmp.resolve("outside").createDirectories().resolve("notes.txt")
        outside.writeText("mine")
        val src = tmp.resolve("src").createDirectories()
        src.resolve("antigravity").writeText("binary")
        Files.createSymbolicLink(src.resolve("link"), outside.parent)
        val archive = tmp.resolve("cli.tar.gz")
        assertEquals(0, ProcessBuilder("tar", "-czf", archive.toString(), "-C", src.toString(), "antigravity", "link").start().waitFor())
        repeat(2) { installFrom(archive, "./antigravity") }
        assertEquals("mine", outside.readText())
        assertFalse(Files.isExecutable(outside))
    }

    @Test
    fun failedInstallKeepsTheOldAgent() {
        val old = tmp.resolve("home/agents/agent").createDirectories().resolve("antigravity")
        old.writeText("old")
        val zip = tmp.resolve("cli.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use {
            it.putNextEntry(ZipEntry("antigravity/"))
            it.closeEntry()
        }
        assertThrows<PackageException> { installFrom(zip, "./antigravity") }
        assertEquals("old", old.readText())
        assertFalse(tmp.resolve("home/agents/agent.part").exists())
    }

    @Test
    fun installsPlainWindowsExeWithLauncherAndArgs() {
        val exe = tmp.resolve("cli_windows_x64.exe")
        exe.writeText("MZ-fake-pe")
        val win = Platform("windows", "x64")
        val home = tmp.resolve("My Mindcraft (x86) & Co")
        val layout = installFrom(
            exe,
            cmd = "./cli_windows_x64.exe",
            args = listOf("acp", "--process-per-session"),
            agentId = "antigravity-acp",
            launcher = "agy_acp_server",
            platform = win,
            home = home,
        )
        val installed = layout.home.resolve("agents/antigravity-acp/cli_windows_x64.exe")
        assertEquals("MZ-fake-pe", installed.readText())
        assertEquals("2\n", layout.home.resolve("agents/antigravity-acp/VERSION").readText())
        assertFalse(layout.home.resolve("agents/downloads/cli_windows_x64.exe").exists())

        val launcher = AcpAgents.bin(layout).resolve("agy_acp_server.cmd")
        assertTrue(launcher.exists())
        val content = launcher.readText()
        assertTrue(content.split('\n').dropLast(1).all { it.endsWith("\r") }, "launcher .cmd must use CRLF")
        assertEquals(
            "@echo off\r\n" +
                "setlocal disabledelayedexpansion\r\n" +
                "REM antigravity-acp 2 from the ACP registry, installed by mindcraft\r\n" +
                "\"%~dp0..\\antigravity-acp\\cli_windows_x64.exe\" acp --process-per-session %*\r\n",
            content,
        )

        val env = AcpAgents.withPath(layout, mapOf("Path" to "C:\\Windows", "ComSpec" to "C:\\Windows\\System32\\cmd.exe"), platform = win, pathSeparator = ";")
        val path = AcpAgents.pathEnv(env)!!
        assertEquals(AcpAgents.bin(layout).toString(), path.split(';').first())
        assertFalse(path.contains("downloads"))
        val found = Checks.which("agy_acp_server", path, windows = true, pathSeparator = ";", pathExt = ".COM;.EXE;.BAT;.CMD")
        assertEquals(launcher.toAbsolutePath().normalize(), found?.toAbsolutePath()?.normalize())

        val procCmd = AcpAgents.processCommand(listOf("agy_acp_server"), env, windows = true, pathSeparator = ";")
        assertEquals(
            listOf("C:\\Windows\\System32\\cmd.exe", "/d", "/c", "@", "\"${launcher.toAbsolutePath().normalize()}\""),
            procCmd,
        )
    }

    @Test
    fun upgradesOldWindowsInstallToPlainExeAndLauncher() {
        val win = Platform("windows", "x64")
        val home = tmp.resolve("home")
        val oldExe = home.resolve("agents/antigravity-acp").createDirectories().resolve("agy_acp_server.exe")
        oldExe.writeText("old-v1.4.5")
        val newExe = tmp.resolve("cli_windows_x64.exe")
        newExe.writeText("new-v1.6.2")

        val layout = installFrom(
            newExe,
            cmd = "./cli_windows_x64.exe",
            args = listOf("acp", "--process-per-session"),
            agentId = "antigravity-acp",
            launcher = "agy_acp_server",
            platform = win,
            home = home,
        )
        assertFalse(oldExe.exists())
        assertEquals("new-v1.6.2", layout.home.resolve("agents/antigravity-acp/cli_windows_x64.exe").readText())
        assertTrue(AcpAgents.bin(layout).resolve("agy_acp_server.cmd").exists())
    }

    @Test
    fun installsWindowsZipAgentWithLauncher() {
        val win = Platform("windows", "x64")
        val zip = tmp.resolve("agent-win.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use {
            it.putNextEntry(ZipEntry("agy_acp_server.exe"))
            it.write("zipped-exe".toByteArray())
            it.closeEntry()
        }
        val layout = installFrom(zip, cmd = "./agy_acp_server.exe", args = listOf("--uid="), agentId = "antigravity-acp", launcher = "agy_acp_server", platform = win)
        assertEquals("zipped-exe", layout.home.resolve("agents/antigravity-acp/agy_acp_server.exe").readText())
        val content = AcpAgents.bin(layout).resolve("agy_acp_server.cmd").readText()
        assertTrue(content.contains("\"%~dp0..\\antigravity-acp\\agy_acp_server.exe\" \"--uid=\" %*\r\n"), content)
    }

    @Test
    fun installsPlainUnixBinaryWithLauncher() {
        val linux = Platform("linux", "x64")
        val bin = tmp.resolve("duo-linux-x64")
        bin.writeText("#!/bin/sh\necho hi\n")
        val layout = installFrom(bin, cmd = "./duo-linux-x64", args = listOf("acp"), agentId = "gitlab-duo", launcher = "duo", platform = linux)
        val installed = layout.home.resolve("agents/gitlab-duo/duo-linux-x64")
        assertEquals("#!/bin/sh\necho hi\n", installed.readText())
        assertTrue(Files.isExecutable(installed))
        val launcher = AcpAgents.bin(layout).resolve("duo")
        assertTrue(launcher.exists())
        assertTrue(launcher.readText().contains("'acp' \"\$@\""))

        // versioned raw Unix binary name containing dots in the version (not a file extension)
        val versioned = tmp.resolve("agent-v1.6.2-linux-x64")
        versioned.writeText("#!/bin/sh\necho v2\n")
        val vLayout = installFrom(versioned, cmd = "./agent", args = listOf("acp"), agentId = "ver-agent", launcher = "ver_agent", platform = linux)
        assertEquals("#!/bin/sh\necho v2\n", vLayout.home.resolve("agents/ver-agent/agent").readText())
    }

    @Test
    fun sanitizesDownloadFileNamesAndHandlesQueryStrings() {
        val win = Platform("windows", "x64")
        val layout = Layout(tmp.resolve("sanitized-home"))
        val downloads = layout.home.resolve("agents/downloads").createDirectories()
        val cached = downloads.resolve("cli_1.6.2.exe")
        cached.writeText("MZ-sanitized")
        val sha = MessageDigest.getInstance("SHA-256").digest(cached.readBytes()).joinToString("") { "%02x".format(it) }
        val json = """{"agents": [{"id": "antigravity-acp", "version": "1.6.2", "distribution": {"binary": {"windows-x86_64":
            {"archive": "https://example.invalid/dl/cli:1.6.2.exe?token=abc&sig=1", "cmd": "./cli_windows_x64.exe", "sha256": "$sha", "args": ["acp"]}}}}]}"""
        AcpAgents.install(layout, "antigravity-acp", "agy_acp_server", {}, { json }, win)
        assertEquals("MZ-sanitized", layout.home.resolve("agents/antigravity-acp/cli_windows_x64.exe").readText())
        assertTrue(AcpAgents.bin(layout).resolve("agy_acp_server.cmd").exists())
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun rejectsSymlinkedCmdEscapingAgentFolder() {
        val outside = tmp.resolve("outside-bin").also { it.writeText("secret") }
        val src = tmp.resolve("evil-src").createDirectories()
        Files.createSymbolicLink(src.resolve("antigravity"), outside)
        val archive = tmp.resolve("evil.tar.gz")
        assertEquals(0, ProcessBuilder("tar", "-czf", archive.toString(), "-C", src.toString(), "antigravity").start().waitFor())
        val home = tmp.resolve("home-symlink")
        val old = home.resolve("agents/agent").createDirectories().resolve("antigravity")
        old.writeText("old")
        assertThrows<PackageException> { installFrom(archive, "./antigravity", home = home) }
        assertEquals("old", old.readText())
    }

    @Test
    fun rejectsUnsupportedFormatsAndUnsafeRegistryCommandsWithoutTouchingOldAgent() {
        val win = Platform("windows", "x64")
        val home = tmp.resolve("home")
        val old = home.resolve("agents/agent").createDirectories().resolve("cli.exe")
        old.writeText("old")

        val msi = tmp.resolve("setup.msi")
        msi.writeText("not-an-archive")
        assertThrows<PackageException> { installFrom(msi, cmd = "./cli.exe", platform = win, home = home) }
        assertEquals("old", old.readText())
        assertFalse(home.resolve("agents/agent.part").exists())

        val exe = tmp.resolve("cli.exe")
        exe.writeText("bin")
        assertThrows<PackageException> { installFrom(exe, cmd = "../escape.exe", platform = win, home = home) }
        assertThrows<PackageException> { installFrom(exe, cmd = "./cli.exe", args = listOf("a\" & calc"), platform = win, home = home) }
        assertThrows<PackageException> { installFrom(exe, cmd = "./cli.exe", args = listOf("a\nb"), platform = win, home = home) }
        assertEquals("old", old.readText())
    }

    @Test
    fun quotesCmdLauncherArgsSafely() {
        assertEquals("acp", AcpAgents.cmdArg("acp"))
        assertEquals("--process-per-session", AcpAgents.cmdArg("--process-per-session"))
        assertEquals("\"--uid=\"", AcpAgents.cmdArg("--uid="))
        assertEquals("\"hello world\"", AcpAgents.cmdArg("hello world"))
        assertEquals("\"100%%\"", AcpAgents.cmdArg("100%"))
        assertEquals("\"a&b\"", AcpAgents.cmdArg("a&b"))
        assertEquals("\"C:\\dir\\\\\"", AcpAgents.cmdArg("C:\\dir\\"))
        assertEquals("\"\"", AcpAgents.cmdArg(""))
        assertThrows<IllegalArgumentException> { AcpAgents.cmdArg("a\"b") }
        assertThrows<IllegalArgumentException> { AcpAgents.cmdArg("a\nb") }
        assertEquals("\"C:\\my dir\\\\\"", AcpAgents.quoteForCmd("C:\\my dir\\", allowAmbiguous = true))
        assertEquals("\"C:\\my dir\\\"", AcpAgents.quoteForCmd("C:\\my dir\\", allowAmbiguous = false))
        assertThrows<IllegalArgumentException> { AcpAgents.quoteForCmd("a\" & calc") }
    }

    @Test
    fun windowsWhichPrefersPathextHandlesQuotedPathAndIgnoresUnrunnableShims() {
        val dir = tmp.resolve("npm").createDirectories()
        dir.resolve("claude-agent-acp").writeText("#!/bin/sh\n")
        val cmd = dir.resolve("claude-agent-acp.cmd")
        cmd.writeText("@echo off\r\n")
        assertEquals(cmd, Checks.which("claude-agent-acp", dir.toString(), windows = true, pathSeparator = ";", pathExt = ".COM;.EXE;.BAT;.CMD"))
        assertEquals(cmd, Checks.which(dir.resolve("claude-agent-acp").toString(), "", windows = true, pathSeparator = ";", pathExt = ".COM;.EXE;.BAT;.CMD"))

        // lone extensionless sh shim or .js file in an earlier dir must not shadow a real .cmd/.exe in a later quoted dir
        val unixDir = tmp.resolve("git-usr-bin").createDirectories()
        unixDir.resolve("mycli").writeText("#!/bin/sh\n")
        unixDir.resolve("mycli.js").writeText("console.log(1)\n")
        val quotedDir = tmp.resolve("Program Files;v2").createDirectories()
        val realExe = quotedDir.resolve("mycli.exe").also { it.writeText("MZ") }
        assertEquals(null, Checks.which("mycli", unixDir.toString(), windows = true, pathSeparator = ";", pathExt = ".COM;.EXE;.BAT;.CMD;.JS;.VBS"))
        assertEquals(realExe, Checks.which("mycli", "$unixDir;\"$quotedDir\"", windows = true, pathSeparator = ";", pathExt = "JS;EXE;CMD"))

        // firstWord handles quotes and tabs
        assertEquals("C:\\My Agents\\agy.cmd", Checks.firstWord("\"C:\\My Agents\\agy.cmd\" --acp"))
        assertEquals("agy_acp_server", Checks.firstWord("agy_acp_server\t--acp"))
    }

    @Test
    fun windowsEnvMergeAndWithPathDeduplicatePathCasing() {
        val win = Platform("windows", "x64")
        val layout = Layout(tmp.resolve("win-env"))
        AcpAgents.bin(layout).createDirectories()
        val merged = AcpAgents.mergeEnv(
            mapOf("Path" to "C:\\Windows", "ComSpec" to "C:\\Windows\\System32\\cmd.exe"),
            mapOf("PATH" to "C:\\Custom"),
            windows = true,
        )
        assertEquals(1, merged.keys.count { it.equals("PATH", ignoreCase = true) })
        assertEquals("C:\\Custom", AcpAgents.pathEnv(merged))

        // even if a map somehow has both Path and PATH, withPath deduplicates on Windows and prepends agents/bin
        val dup = linkedMapOf("Path" to "C:\\Windows", "PATH" to "C:\\Custom")
        val withAgents = AcpAgents.withPath(layout, dup, platform = win, pathSeparator = ";")
        assertEquals(1, withAgents.keys.count { it.equals("PATH", ignoreCase = true) })
        assertEquals("${AcpAgents.bin(layout)};C:\\Custom", AcpAgents.pathEnv(withAgents))
    }

    @Test
    fun tokenizesCommands() {
        assertEquals(listOf("gemini", "--acp"), AcpAgents.tokenize(" gemini  --acp "))
        assertEquals(listOf("/opt/my agent/run", "-x"), AcpAgents.tokenize("\"/opt/my agent/run\" -x"))
    }
}

// run with: ACP_PROBE=<cmd> ./gradlew :package-cli:test --tests '*AcpProbeLive*'
@EnabledIfEnvironmentVariable(named = "ACP_PROBE", matches = ".+")
class AcpProbeLiveTest {
    @Test
    fun probe() {
        val result = AcpAgents.probe(AcpAgents.tokenize(System.getenv("ACP_PROBE")), System.getenv(), System.getenv("ACP_PROBE_AUTH"), 120_000)
        println("ACP probe: $result")
        assertTrue((result["models"] as? JsonArray) != null || result["authMethods"] != null)
    }
}

// run with: AGY_ZIP=<path> ./gradlew :package-cli:test --tests '*AcpInstallLive*'
@EnabledIfEnvironmentVariable(named = "AGY_ZIP", matches = ".+")
class AcpInstallLiveTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun install() {
        val layout = Layout(tmp)
        val zip = Path.of(System.getenv("AGY_ZIP"))
        val downloads = layout.home.resolve("agents/downloads").createDirectories()
        Files.copy(zip, downloads.resolve(zip.fileName))
        val version = AcpAgents.install(layout, "antigravity-acp", "agy_acp_server", ::println)
        println("installed $version")
        val vars = AcpAgents.withPath(layout, System.getenv())
        val exe = Checks.which("agy_acp_server", AcpAgents.pathEnv(vars))!!
        val result = AcpAgents.probe(listOf(exe.toString()), vars, null, 120_000)
        println("ACP probe via launcher: $result")
        assertTrue(result["authMethods"].toString().contains("oauth-personal"))
    }
}
