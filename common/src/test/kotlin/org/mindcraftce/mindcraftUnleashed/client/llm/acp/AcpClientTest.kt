package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import java.nio.file.Files
import java.nio.file.Path

@Timeout(90)
class AcpClientTest {

    @TempDir
    lateinit var workDir: Path

    private fun fakeAgentCommand(mode: String, logFile: Path? = null): String {
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        val logArgs = logFile?.let { " --log \"$it\"" } ?: ""
        return "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent $mode$logArgs"
    }

    private fun readEvents(logFile: Path): List<String> =
        if (Files.exists(logFile)) Files.readAllLines(logFile).filter { it.isNotBlank() } else emptyList()

    private suspend fun awaitEvent(logFile: Path, event: String, timeoutMs: Long = 10_000L): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val events = readEvents(logFile)
            if (event in events) return events
            delay(25)
        }
        error("Timed out waiting for '$event'; saw: ${readEvents(logFile)}")
    }

    private fun isPidAlive(pid: Long): Boolean =
        ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    private fun config(mode: String, autoApprove: Boolean = false, timeoutSeconds: Int = 30, logFile: Path? = null) = LlmConfig(
        provider = "acp",
        acpCommand = fakeAgentCommand(mode, logFile),
        timeoutSeconds = timeoutSeconds,
        acpAutoApprove = autoApprove,
    )

    @Test
    fun completionStreamsChunks() = runBlocking {
        val client = AcpClient(config("happy"), cwdOverride = workDir)
        val streamed = mutableListOf<String>()

        val response = client.chatCompletion(
            messages = listOf(
                ChatMessage(role = "system", content = "You are a bot. MARKER_SYS"),
                ChatMessage(role = "user", content = "hello MARKER_USER"),
            ),
            onToken = { streamed.add(it) },
        )

        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("ok;sys=true;user=true", response.content)
        assertEquals("stop", response.finishReason)
        assertEquals(listOf("ok;", "sys=true;user=true"), streamed)
        val reasoning = response.reasoning ?: ""
        assertTrue("pondering the transcript" in reasoning, "reasoning was: $reasoning")
        assertTrue("[agent tool] Read imaginary file" in reasoning, "reasoning was: $reasoning")
        assertEquals(120, response.usage?.promptTokens)
        assertEquals(30, response.usage?.completionTokens)
    }

    @Test
    fun secondCallReusesPooledConnection() = runBlocking {
        val client = AcpClient(config("happy"), cwdOverride = workDir)
        val first = client.chatCompletion(listOf(ChatMessage("user", "MARKER_USER")))
        val second = client.chatCompletion(listOf(ChatMessage("user", "MARKER_USER")))
        assertFalse(first.isError)
        assertFalse(second.isError)
        assertEquals(first.content, second.content)
    }

    @Test
    fun permissionRequestsAreRejectedByDefault() = runBlocking {
        val client = AcpClient(config("permission"), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "do something")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("perm=reject-once", response.content)
    }

    @Test
    fun permissionRequestsAreApprovedWhenAcpAutoApprove() = runBlocking {
        val client = AcpClient(config("permission", autoApprove = true), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "do something")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("perm=allow-once", response.content)
    }

    @Test
    fun jailedAgentOnlyWritesInsideCwd() = runBlocking {
        val cwd = workDir.resolve("staging").also { Files.createDirectories(it) }
        Files.writeString(workDir.resolve("secret.txt"), "key")
        val client = AcpClient(config("jail", autoApprove = true).copy(acpFilePolicy = "jail"), cwdOverride = cwd)
        val response = client.chatCompletion(listOf(ChatMessage("user", "write a tool")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("fs=true;w_in=ok;w_out=err;r_out=err;exec=reject-once", response.content)
        assertEquals("// ok", Files.readString(cwd.resolve("tools/ok.js")))
        assertFalse(Files.exists(workDir.resolve("escape.txt")))
    }

    @Test
    fun silentAgentCancelsTurnAfterIdleTimeout() = runBlocking {
        val client = AcpClient(config("hang", timeoutSeconds = 5), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "never answered")))
        assertTrue(response.isError)
        assertTrue("no sign of work" in (response.content ?: ""), response.content)
    }

    @Test
    fun activeAgentRunsPastIdleTimeout() = runBlocking {
        val ok = AcpClient(config("slow", timeoutSeconds = 5), cwdOverride = workDir).chatCompletion(listOf(ChatMessage("user", "work")))
        assertFalse(ok.isError, ok.content)
        assertEquals("done", ok.content)
        val capped = AcpClient(config("slow", timeoutSeconds = 5).copy(acpMaxTurnSeconds = 3, acpCommand = fakeAgentCommand("slow") + " cap"),
            cwdOverride = workDir).chatCompletion(listOf(ChatMessage("user", "work")))
        assertTrue("ran over 3s" in capped.content.orEmpty(), capped.content)
    }

    @Test
    fun reusesSessionForIncrementalHistory() = runBlocking {
        val client = AcpClient(config("count"), cwdOverride = workDir)
        val system = ChatMessage("system", "rules MARKER_SYS")
        val first = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_ONE")))
        assertTrue(first.content!!.startsWith("sessions=1;"), first.content)
        assertTrue(first.content.endsWith("seen=MARKER_SYS,MARKER_ONE"), first.content)
        val second = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_ONE"), ChatMessage("assistant", first.content), ChatMessage("user", "MARKER_TWO")))
        assertTrue(second.content!!.startsWith("sessions=1;"), second.content)
        assertTrue(second.content.endsWith("seen=MARKER_TWO"), second.content)
        val third = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_SUMMARY")))
        assertTrue(third.content!!.startsWith("sessions=2;"), third.content)
        val fresh = AcpClient(config("count").copy(acpReuseSession = false, acpCommand = fakeAgentCommand("count") + " fresh"), cwdOverride = workDir)
        fresh.chatCompletion(listOf(system, ChatMessage("user", "a")))
        val again = fresh.chatCompletion(listOf(system, ChatMessage("user", "a"), ChatMessage("assistant", "x"), ChatMessage("user", "MARKER_B")))
        assertTrue(again.content!!.startsWith("sessions=2;") && "MARKER_SYS" in again.content, again.content)
    }

    @Test
    fun keptSessionIsNotSentItsOwnMcpResults() = runBlocking {
        val client = AcpClient(config("count"), cwdOverride = workDir, lane = "mcp-results")
        fun called(id: String) = listOf(ToolCall(id, function = FunctionCall("say", "{}")))
        val one = ChatMessage("user", "MARKER_ONE")
        val first = client.chatCompletion(listOf(one, ChatMessage("user", "status")))
        val second = client.chatCompletion(listOf(
            one,
            ChatMessage("assistant", first.content, toolCalls = called("mcp-1")),
            ChatMessage("tool", "MARKER_OWN", toolCallId = "mcp-1", name = "say"),
            ChatMessage("assistant", "MARKER_OTHER_MODEL", toolCalls = called("mcp-2")),
            ChatMessage("tool", "MARKER_OTHER_RESULT", toolCallId = "mcp-2", name = "say"),
            ChatMessage("user", "MARKER_TWO"),
        ))
        assertTrue(second.content!!.startsWith("sessions=1;"), second.content)
        assertTrue(second.content.endsWith("seen=MARKER_OTHER_MODEL,MARKER_OTHER_RESULT,MARKER_TWO"), second.content)
    }

    @Test
    fun eachLaneRunsItsOwnAgentProcess() = runBlocking {
        fun pid(lane: String) = runBlocking {
            AcpClient(config("count"), cwdOverride = workDir, lane = lane).chatCompletion(listOf(ChatMessage("user", "x"))).content!!
                .substringAfter("pid=").substringBefore(";")
        }
        assertTrue(pid("brain") != pid("task"))
        assertEquals(pid("task"), pid("task"))
    }

    @Test
    fun anotherProviderSKeyIsRecognized() {
        assertEquals("OpenRouter", AcpClient.foreignKey("codex", "sk-or-v1-abc"))
        assertEquals("OpenRouter", AcpClient.foreignKey("claude-code", "sk-or-v1-abc"))
        assertEquals(null, AcpClient.foreignKey("codex", "sk-proj-abc"))
        assertEquals("OpenAI", AcpClient.foreignKey("claude-code", "sk-proj-abc"))
        assertEquals(null, AcpClient.foreignKey("claude-code", "sk-ant-api03-abc"))
        assertEquals("OpenAI", AcpClient.foreignKey("antigravity", "sk-abc"))
        assertEquals(null, AcpClient.foreignKey("antigravity", "AIzaSyabc"))
        assertEquals(null, AcpClient.foreignKey("acp", "sk-or-v1-abc"))
    }

    private suspend fun ask(config: LlmConfig): String {
        val r = AcpClient(config, cwdOverride = workDir).chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertFalse(r.isError, "unexpected error: ${r.content}")
        return r.content!!
    }

    @Test
    fun testPicksModel() = runBlocking {
        assertEquals("model=sonnet;effort=high", ask(config("options").copy(model = "sonnet", reasoningEffort = "high")))
        assertEquals("model=opus;effort=low", ask(config("options").copy(model = "OPUS", reasoningEffort = "low")))
        assertEquals("model=opus;effort=low", ask(config("options").copy(model = "gpt-9", reasoningEffort = null)))
    }

    @Test
    fun setsEffortViaLegacyModelIdSuffix() = runBlocking {
        assertEquals("model=gpt-b;legacy=gpt-b[high]", ask(config("legacy").copy(model = "gpt-b", reasoningEffort = "high")))
    }

    @Test
    fun testAppliesEffortOptionsRevealedAfterModelChange() = runBlocking {
        assertEquals("model=gpt-b;effort=high", ask(config("codex").copy(model = "openai/gpt-b", reasoningEffort = "high")))
        assertEquals("model=gpt-a;effort=medium", ask(config("codex").copy(acpCommand = fakeAgentCommand("codex") + " a", model = "gpt-a", reasoningEffort = "high")))
    }

    @Test
    fun authenticatesWithApiKeyMethod() = runBlocking {
        val failed = AcpClient(config("auth").copy(model = ""), cwdOverride = workDir).chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue(failed.isError)
        assertTrue("oauth-personal, api-key" in failed.content.orEmpty(), failed.content)
        // different command args so they get separate pooled processes that start unauthenticated
        assertEquals("model=default;effort=medium", ask(config("auth").copy(model = "", apiKey = "k-123", acpCommand = fakeAgentCommand("auth") + " keyed")))
        val wrong = AcpClient(config("auth").copy(model = "", acpAuthMethod = "nope", acpCommand = fakeAgentCommand("auth") + " wrong"), cwdOverride = workDir)
            .chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue("acpAuthMethod 'nope'" in wrong.content.orEmpty(), wrong.content)
    }

    @Test
    fun commandTokenizerHonorsQuotes() {
        assertEquals(
            listOf("/opt/some dir/java", "-cp", "a:b", "Main", "happy"),
            AcpConnections.tokenize("\"/opt/some dir/java\" -cp \"a:b\" Main happy"),
        )
        assertEquals(listOf("gemini", "--experimental-acp"), AcpConnections.tokenize("gemini --experimental-acp"))
    }

    @Test
    fun resolvesWindowsCmdLaunchersAndExecutablesOnPath() {
        val bin = workDir.resolve("My Agents (x86)/bin").also { Files.createDirectories(it) }
        val agyCmd = bin.resolve("agy_acp_server.cmd").also { Files.writeString(it, "@echo off\r\n") }
        bin.resolve("claude-agent-acp").also { Files.writeString(it, "#!/bin/sh\n") }
        val claudeCmd = bin.resolve("claude-agent-acp.cmd").also { Files.writeString(it, "@echo off\r\n") }
        val toolExe = bin.resolve("tool.exe").also { Files.writeString(it, "MZ") }
        val env = mapOf(
            "Path" to bin.toString(),
            "PATHEXT" to ".COM;.EXE;.BAT;.CMD",
            "ComSpec" to "C:\\Windows\\System32\\cmd.exe",
        )

        // non-windows leaves commands untouched
        assertEquals(listOf("agy_acp_server"), AcpConnections.resolveCommand(listOf("agy_acp_server"), env, windows = false))

        // bare .cmd launcher resolved via Path + PATHEXT and wrapped for cmd.exe with safe quoting (no `call` caret-doubling)
        assertEquals(
            listOf("C:\\Windows\\System32\\cmd.exe", "/d", "/c", "@", "\"$agyCmd\"", "--flag", "\"a b\"", "\"--uid=1\"", "\"a^b\""),
            AcpConnections.resolveCommand(listOf("agy_acp_server", "--flag", "a b", "--uid=1", "a^b"), env, windows = true, pathSeparator = ";"),
        )

        // npm installs both extensionless sh shim and .cmd; windows picks .cmd
        assertEquals(
            listOf("C:\\Windows\\System32\\cmd.exe", "/d", "/c", "@", "\"$claudeCmd\""),
            AcpConnections.resolveCommand(listOf("claude-agent-acp"), env, windows = true, pathSeparator = ";"),
        )

        // plain .exe runs directly without cmd.exe
        assertEquals(
            listOf(toolExe.toString(), "--acp"),
            AcpConnections.resolveCommand(listOf("tool", "--acp"), env, windows = true, pathSeparator = ";"),
        )

        // quoted PATH entries (even containing ';'), PATHEXT without leading dots, and ignoring non-CreateProcess .js/.vbs
        val quotedDir = workDir.resolve("Tools;v2/bin").also { Files.createDirectories(it) }
        val shimOnlyDir = workDir.resolve("git-bash/bin").also { Files.createDirectories(it) }
        shimOnlyDir.resolve("myagent").also { Files.writeString(it, "#!/bin/sh\n") }
        shimOnlyDir.resolve("myagent.js").also { Files.writeString(it, "console.log(1)\n") }
        val realCmd = quotedDir.resolve("myagent.cmd").also { Files.writeString(it, "@echo off\r\n") }
        val quotedEnv = mapOf(
            "Path" to "$shimOnlyDir;\"$quotedDir\"",
            "PATHEXT" to "JS;VBS;EXE;CMD",
            "ComSpec" to "\"C:\\Windows\\System32\\cmd.exe\"",
        )
        assertEquals(
            listOf("C:\\Windows\\System32\\cmd.exe", "/d", "/c", "@", "\"$realCmd\""),
            AcpConnections.resolveCommand(listOf("myagent"), quotedEnv, windows = true, pathSeparator = ";"),
        )

        // trailing backslash quoting matches both VERIFICATION_LEGACY (allowAmbiguous=true) and VERIFICATION_WIN32_SAFE (false)
        assertEquals("\"C:\\my dir\\\\\"", AcpConnections.quoteForCmd("C:\\my dir\\", allowAmbiguous = true))
        assertEquals("\"C:\\my dir\\\"", AcpConnections.quoteForCmd("C:\\my dir\\", allowAmbiguous = false))
        assertEquals("\"\"", AcpConnections.quoteForCmd(""))

        // embedded quotes, CR, LF, NUL are rejected for .cmd/.bat to prevent command injection
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            AcpConnections.resolveCommand(listOf("agy_acp_server", "a\" & calc"), env, windows = true, pathSeparator = ";")
        }
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            AcpConnections.resolveCommand(listOf("agy_acp_server", "a\nb"), env, windows = true, pathSeparator = ";")
        }
    }

    @Test
    fun closesPreviousSessionWhenHistoryDivergesAndWhenReuseDisabled() = runBlocking {
        val log = workDir.resolve("diverge.log")
        val client = AcpClient(config("count", logFile = log), cwdOverride = workDir, lane = "diverge")
        try {
            val sys = ChatMessage("system", "rules MARKER_SYS")
            val first = client.chatCompletion(listOf(sys, ChatMessage("user", "MARKER_ONE")))
            assertTrue("open=1;closed=0;" in first.content!!, first.content)

            val reused = client.chatCompletion(listOf(sys, ChatMessage("user", "MARKER_ONE"), ChatMessage("assistant", first.content), ChatMessage("user", "MARKER_TWO")))
            assertTrue("sessions=1;" in reused.content!! && "open=1;closed=0;" in reused.content, reused.content)

            // non-incremental history (task switch / brain reset) closes sess_fake_1 before creating sess_fake_2
            val switched = client.chatCompletion(listOf(sys, ChatMessage("user", "MARKER_RESET"), ChatMessage("assistant", "ack"), ChatMessage("user", "MARKER_RESET_NEXT")))
            assertTrue("sessions=2;" in switched.content!! && "open=1;closed=1;" in switched.content, switched.content)

            val switchedAgain = client.chatCompletion(listOf(sys, ChatMessage("user", "MARKER_RESET_2")))
            assertTrue("sessions=3;" in switchedAgain.content!! && "open=1;closed=2;" in switchedAgain.content, switchedAgain.content)
        } finally {
            client.close()
        }
        assertEquals(
            listOf("new:sess_fake_1", "close:sess_fake_1", "new:sess_fake_2", "close:sess_fake_2", "new:sess_fake_3"),
            readEvents(log).take(5),
        )

        // acpReuseSession=false closes the session immediately at the end of each turn
        val oneOffLog = workDir.resolve("oneoff.log")
        val oneOff = AcpClient(
            config("count", logFile = oneOffLog).copy(acpReuseSession = false),
            cwdOverride = workDir,
            lane = "oneoff",
        )
        try {
            val r = oneOff.chatCompletion(listOf(ChatMessage("user", "MARKER_SINGLE")))
            assertFalse(r.isError, r.content)
            val events = readEvents(oneOffLog)
            assertEquals(listOf("new:sess_fake_1", "close:sess_fake_1"), events)
        } finally {
            oneOff.close()
        }
    }

    @Test
    fun evictingOldConversationsClosesTheirSessionsInLruOrder() = runBlocking {
        val log = workDir.resolve("evict.log")
        val client = AcpClient(config("count", logFile = log), cwdOverride = workDir, lane = "evict")
        try {
            val replies = (1..4).map { i ->
                val r = client.chatCompletion(listOf(ChatMessage("system", "sys_$i"), ChatMessage("user", "MARKER_$i")))
                val text = r.content!!
                assertTrue("open=$i;closed=0;" in text, text)
                text
            }
            // touch conversation 1 so conversation 2 becomes least recently used
            val kept1 = client.chatCompletion(listOf(
                ChatMessage("system", "sys_1"),
                ChatMessage("user", "MARKER_1"),
                ChatMessage("assistant", replies[0]),
                ChatMessage("user", "MARKER_1B"),
            ))
            assertTrue("sessions=4;" in kept1.content!! && "open=4;closed=0;" in kept1.content, kept1.content)

            // 5th distinct conversation evicts conversation 2 (sess_fake_2) and closes it
            val fifth = client.chatCompletion(listOf(ChatMessage("system", "sys_5"), ChatMessage("user", "MARKER_5")))
            assertTrue("sessions=5;" in fifth.content!! && "open=4;closed=1;" in fifth.content, fifth.content)
            val events = readEvents(log)
            assertTrue("close:sess_fake_2" in events, "expected sess_fake_2 to be evicted, got: $events")
            assertFalse("close:sess_fake_1" in events, "recently used sess_fake_1 should stay open: $events")
        } finally {
            client.close()
        }
    }

    @Test
    fun cancellingTurnDuringPendingSessionNewClosesOrphanedSession() = runBlocking {
        val log = workDir.resolve("cancel-new.log")
        val client = AcpClient(config("slow-new", logFile = log), cwdOverride = workDir, lane = "cancel-new")
        try {
            val job = launch(Dispatchers.IO) {
                client.chatCompletion(listOf(ChatMessage("user", "MARKER_ABORT")))
            }
            awaitEvent(log, "new_start:sess_fake_1")
            job.cancelAndJoin()

            // the agent finishes creating sess_fake_1 after cancellation; AcpConnection must close it automatically
            val events = awaitEvent(log, "close:sess_fake_1")
            assertTrue("new:sess_fake_1" in events, "events: $events")

            // subsequent turn works cleanly and only its own session is open
            val next = client.chatCompletion(listOf(ChatMessage("user", "MARKER_OK")))
            assertFalse(next.isError, next.content)
            assertTrue("sessions=2;" in next.content!! && "open=1;closed=1;" in next.content, next.content)
        } finally {
            client.close()
        }
    }

    @Test
    fun cancellingTurnDuringApplySessionSettingsClosesCreatedSession() = runBlocking {
        val log = workDir.resolve("cancel-config.log")
        val cfg = config("slow-config", logFile = log).copy(model = "sonnet")
        val client = AcpClient(cfg, cwdOverride = workDir, lane = "cancel-config")
        try {
            val job = launch(Dispatchers.IO) {
                client.chatCompletion(listOf(ChatMessage("user", "MARKER_ABORT")))
            }
            awaitEvent(log, "config_start:sess_fake_1")
            job.cancelAndJoin()

            val events = awaitEvent(log, "close:sess_fake_1")
            assertTrue("new:sess_fake_1" in events, "events: $events")
        } finally {
            client.close()
        }
    }

    @Test
    fun cancellingTurnDuringPromptCancelsAndClosesSession() = runBlocking {
        val log = workDir.resolve("cancel-prompt.log")
        val client = AcpClient(config("hang", logFile = log), cwdOverride = workDir, lane = "cancel-prompt")
        try {
            val job = launch(Dispatchers.IO) {
                client.chatCompletion(listOf(ChatMessage("user", "MARKER_HANG")))
            }
            awaitEvent(log, "prompt_start:sess_fake_1")
            job.cancelAndJoin()

            val events = awaitEvent(log, "close:sess_fake_1")
            assertTrue("cancel:sess_fake_1" in events, "events: $events")
        } finally {
            client.close()
        }
    }

    @Test
    fun doesNotSendSessionCloseWhenAgentDoesNotAdvertiseCapability() = runBlocking {
        val log = workDir.resolve("no-close.log")
        val client = AcpClient(config("no-close", logFile = log), cwdOverride = workDir, lane = "no-close")
        try {
            val r1 = client.chatCompletion(listOf(ChatMessage("user", "MARKER_1")))
            val r2 = client.chatCompletion(listOf(ChatMessage("user", "MARKER_2")))
            assertFalse(r1.isError, r1.content)
            assertFalse(r2.isError, r2.content)
        } finally {
            client.close()
        }
        val events = readEvents(log)
        assertEquals(listOf("new:sess_fake_1", "new:sess_fake_2"), events)
    }

    @Test
    fun closingOneClientOnSharedConnectionClosesItsSessionsWithoutKillingSibling() = runBlocking {
        val log = workDir.resolve("shared.log")
        val cfg = config("count", logFile = log)
        val c1 = AcpClient(cfg, cwdOverride = workDir, lane = "shared-ref")
        val c2 = AcpClient(cfg, cwdOverride = workDir, lane = "shared-ref")
        val pid: Long
        try {
            val r1 = c1.chatCompletion(listOf(ChatMessage("system", "s1"), ChatMessage("user", "MARKER_1")))
            val r2 = c2.chatCompletion(listOf(ChatMessage("system", "s2"), ChatMessage("user", "MARKER_2")))
            val pid1 = r1.content!!.substringAfter("pid=").substringBefore(";").toLong()
            val pid2 = r2.content!!.substringAfter("pid=").substringBefore(";").toLong()
            assertEquals(pid1, pid2)
            assertTrue("open=2;closed=0;" in r2.content, r2.content)
            pid = pid1

            // closing c1 closes sess_fake_1 via session/close but keeps the shared subprocess alive for c2
            c1.close()
            awaitEvent(log, "close:sess_fake_1")
            assertTrue(isPidAlive(pid), "shared subprocess should still be alive while c2 holds a ref")

            val r2Next = c2.chatCompletion(listOf(
                ChatMessage("system", "s2"),
                ChatMessage("user", "MARKER_2"),
                ChatMessage("assistant", r2.content),
                ChatMessage("user", "MARKER_2B"),
            ))
            assertTrue("sessions=2;" in r2Next.content!! && "open=1;closed=1;" in r2Next.content, r2Next.content)
        } finally {
            c1.close()
            c2.close()
        }
        assertFalse(isPidAlive(pid), "subprocess should exit once the last client closes")
    }

    @Test
    fun closingClientWhileTurnIsInFlightDefersCleanupUntilTurnCompletes() = runBlocking {
        val log = workDir.resolve("inflight.log")
        val client = AcpClient(config("slow-new", logFile = log), cwdOverride = workDir, lane = "inflight")
        var responsePid = -1L
        val job = launch(Dispatchers.IO) {
            val r = client.chatCompletion(listOf(ChatMessage("user", "MARKER_INFLIGHT")))
            assertFalse(r.isError, r.content)
            responsePid = r.content!!.substringAfter("pid=").substringBefore(";").toLong()
        }
        awaitEvent(log, "new_start:sess_fake_1")
        // close while turn is running: turn must still succeed, then session & process are cleaned up
        client.close()
        job.join()
        assertTrue(responsePid > 0, "turn should have completed cleanly")
        val events = awaitEvent(log, "close:sess_fake_1")
        assertTrue("new:sess_fake_1" in events, "events: $events")
        assertFalse(isPidAlive(responsePid), "subprocess should be terminated after in-flight turn completes")
    }

    @Test
    fun connectionCloseWaitsAndForciblyKillsStubbornParentAndGrandchild() = runBlocking {
        assumeFalse(System.getProperty("os.name", "").lowercase().contains("win"), "POSIX SIGTERM trap test")
        val pidFile = workDir.resolve("stubborn-pids.txt")
        // parent and grandchild both trap SIGTERM; parent answers initialize then blocks on stdin
        val script = workDir.resolve("stubborn-agent.sh")
        Files.writeString(
            script,
            """
            #!/bin/sh
            trap '' TERM
            sh -c 'trap "" TERM; exec sleep 60' &
            child=${'$'}!
            printf '%s %s\n' "${'$'}${'$'}" "${'$'}child" > "$pidFile"
            while IFS= read -r line; do
                case "${'$'}line" in
                    *'"method":"initialize"'*)
                        printf '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":false},"agentInfo":{"name":"stubborn","version":"1"}}}\n'
                        ;;
                esac
            done
            sleep 60
            """.trimIndent() + "\n",
        )
        script.toFile().setExecutable(true)

        val conn = AcpConnections.acquire(AcpConnection.Spec(
            command = listOf("/bin/sh", script.toString()),
            env = emptyMap(),
            autoApprove = false,
            lane = "stubborn-test",
        ))
        try {
            conn.ensureStarted(5_000)
            val deadline = System.currentTimeMillis() + 5_000
            while ((!Files.exists(pidFile) || Files.readString(pidFile).isBlank()) && System.currentTimeMillis() < deadline) {
                delay(25)
            }
            val pids = Files.readString(pidFile).trim().split(Regex("\\s+")).map { it.toLong() }
            assertEquals(2, pids.size, "expected parent and child pids, got: $pids")
            val (parentPid, childPid) = pids
            assertTrue(isPidAlive(parentPid), "parent should be alive before close")
            assertTrue(isPidAlive(childPid), "grandchild should be alive before close")

            conn.close(graceMs = 300, forceWaitMs = 3_000)

            assertFalse(isPidAlive(parentPid), "stubborn parent $parentPid should have been force-killed")
            assertFalse(isPidAlive(childPid), "stubborn grandchild $childPid should have been force-killed")
        } finally {
            AcpConnections.release(conn)
        }
    }

    @Test
    fun connectionCloseForciblyKillsStubbornGrandchildEvenWhenParentExitsFast() = runBlocking {
        assumeFalse(System.getProperty("os.name", "").lowercase().contains("win"), "POSIX SIGTERM trap test")
        val pidFile = workDir.resolve("fast-parent-pids.txt")
        // parent exits immediately on SIGTERM, but grandchild ignores SIGTERM
        val script = workDir.resolve("fast-parent-agent.sh")
        Files.writeString(
            script,
            """
            #!/bin/sh
            sh -c 'trap "" TERM; exec sleep 60' &
            child=${'$'}!
            printf '%s %s\n' "${'$'}${'$'}" "${'$'}child" > "$pidFile"
            while IFS= read -r line; do
                case "${'$'}line" in
                    *'"method":"initialize"'*)
                        printf '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":false},"agentInfo":{"name":"fast-parent","version":"1"}}}\n'
                        ;;
                esac
            done
            """.trimIndent() + "\n",
        )
        script.toFile().setExecutable(true)

        val conn = AcpConnections.acquire(AcpConnection.Spec(
            command = listOf("/bin/sh", script.toString()),
            env = emptyMap(),
            autoApprove = false,
            lane = "fast-parent-test",
        ))
        try {
            conn.ensureStarted(5_000)
            val deadline = System.currentTimeMillis() + 5_000
            while ((!Files.exists(pidFile) || Files.readString(pidFile).isBlank()) && System.currentTimeMillis() < deadline) {
                delay(25)
            }
            val (parentPid, childPid) = Files.readString(pidFile).trim().split(Regex("\\s+")).map { it.toLong() }
            assertTrue(isPidAlive(childPid), "grandchild should be alive before close")

            conn.close(graceMs = 300, forceWaitMs = 3_000)

            assertFalse(isPidAlive(parentPid), "parent $parentPid should be dead")
            assertFalse(isPidAlive(childPid), "stubborn grandchild $childPid should have been force-killed even after parent exited")
        } finally {
            AcpConnections.release(conn)
        }
    }
}
