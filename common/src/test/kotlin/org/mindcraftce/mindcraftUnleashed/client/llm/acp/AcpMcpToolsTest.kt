package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolBridge
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolExecutor
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import java.net.InetSocketAddress
import java.nio.file.Path

@Timeout(90)
class AcpMcpToolsTest {

    @TempDir
    lateinit var workDir: Path

    private lateinit var server: HttpServer
    private lateinit var executor: RecordingExecutor

    private class RecordingExecutor : McpToolExecutor {
        val calls = mutableListOf<Pair<String, String>>()
        override val perTurnCap = 5
        override fun schemas(allowed: Set<String>?): List<ToolSchema> =
            listOf("echoTool", "otherTool")
                .filter { allowed == null || it in allowed }
                .map { name ->
                    ToolSchema(function = ToolFunction(name, "test tool",
                        buildJsonObject { put("type", "object") }))
                }
        val brain by lazy { RecordingExecutor() }
        override fun forLane(lane: String): McpToolExecutor = if (lane == "brain") brain else this
        override suspend fun execute(name: String, argsJson: String): String {
            calls.add(name to argsJson)
            return "did:$name:$argsJson"
        }
    }

    @BeforeEach
    fun setUp() {
        executor = RecordingExecutor()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        McpToolBridge.register(server, authKey = "test-key")
        server.start()
        McpToolBridge.attach(executor, port = server.address.port, authKey = "test-key")
    }

    @AfterEach
    fun tearDown() {
        McpToolBridge.detach()
        server.stop(0)
    }

    private fun fakeAgentCommand(): String {
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        return "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent mcp"
    }

    private fun schemasFor(vararg names: String): List<ToolSchema> = names.map {
        ToolSchema(function = ToolFunction(it, "test tool", buildJsonObject { put("type", "object") }))
    }

    @Test
    fun testAgentReachesBridgeOverHTTP() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir)

        val response = client.chatCompletion(
            messages = listOf(ChatMessage("user", "do the thing")),
            tools = schemasFor("echoTool"),
        )

        assertFalse(response.isError, "unexpected error: ${response.content}")
        val content = response.content ?: ""
        assertTrue("version=2025-06-18" in content, "was: $content")
        assertTrue("tools=1;first=echoTool" in content, "was: $content")
        assertTrue("""result=did:echoTool:{"msg":"hi"}""" in content, "was: $content")
        assertEquals(1, response.externalToolCalls)
        assertEquals(listOf("echoTool" to """{"msg":"hi"}"""), executor.calls)
        assertFalse(McpToolBridge.isOpenWindowTool("echoTool"))
    }

    @Test
    fun brainLaneToolCallsGoToTheBrainExecutor() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        val response = AcpClient(config, cwdOverride = workDir, lane = "brain").chatCompletion(
            messages = listOf(ChatMessage("user", "do the thing")),
            tools = schemasFor("echoTool"),
        )
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals(listOf("echoTool" to """{"msg":"hi"}"""), executor.brain.calls)
        assertTrue(executor.calls.isEmpty())

        // a request without tools (research) must not reach the brain's
        val plain = AcpClient(config, cwdOverride = workDir, lane = "brain").chatCompletion(listOf(ChatMessage("user", "hi")))
        assertEquals("mcp:no-server-advertised", plain.content)
        assertEquals(0, plain.externalToolCalls)
    }

    @Test
    fun noToolsPassedAdvertisesNoMCPServerOnAnyLane() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        for (lane in listOf("social", "rp", "task", "main")) {
            val response = AcpClient(config, cwdOverride = workDir, lane = lane)
                .chatCompletion(listOf(ChatMessage("user", "hello")))
            assertFalse(response.isError, "lane=$lane unexpected error: ${response.content}")
            assertEquals("mcp:no-server-advertised", response.content, "lane=$lane should get no MCP server")
            assertEquals(0, response.externalToolCalls, "lane=$lane should run no external tools")
        }
        for (lane in listOf("task", "brain")) {
            val response = AcpClient(config, cwdOverride = workDir, lane = lane)
                .chatCompletion(listOf(ChatMessage("user", "hello")), tools = emptyList())
            assertFalse(response.isError, "lane=$lane empty tools unexpected error: ${response.content}")
            assertEquals("mcp:no-server-advertised", response.content, "lane=$lane empty tools should get no MCP server")
            assertEquals(0, response.externalToolCalls, "lane=$lane empty tools should run no external tools")
        }
        assertTrue(executor.calls.isEmpty())
        assertTrue(executor.brain.calls.isEmpty())
    }

    @Test
    fun taskLanePassesToolsAndDropsMcpWhenNextRequestHasNone() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir, lane = "task")
        val sys = ChatMessage("system", "task rules")

        val withTool = client.chatCompletion(
            messages = listOf(sys, ChatMessage("user", "do the thing")),
            tools = schemasFor("echoTool"),
        )
        assertFalse(withTool.isError, "unexpected error: ${withTool.content}")
        assertTrue("tools=1;first=echoTool" in (withTool.content ?: ""), "was: ${withTool.content}")
        assertTrue(";delta=false" in (withTool.content ?: ""), "was: ${withTool.content}")
        val taskSid = withTool.content!!.substringAfter(";sid=").substringBefore(";")
        assertEquals(1, withTool.externalToolCalls)
        assertFalse(McpToolBridge.isOpenWindowTool("echoTool"))

        // interleaving a tool-less request on a separate conversation key (e.g. summary sharing taskBase)
        // gets no MCP server and leaves the task conversation reusable
        val summary = client.chatCompletion(
            messages = listOf(ChatMessage("user", "summarize the conversation")),
            tools = null,
        )
        assertFalse(summary.isError, "unexpected error: ${summary.content}")
        assertEquals("mcp:no-server-advertised", summary.content)
        assertEquals(0, summary.externalToolCalls)

        // incremental turn on the task conversation reuses and rearms its MCP window
        val reusedWithTool = client.chatCompletion(
            messages = listOf(
                sys,
                ChatMessage("user", "do the thing"),
                ChatMessage("assistant", withTool.content),
                ChatMessage("user", "do it again"),
            ),
            tools = schemasFor("echoTool"),
        )
        assertFalse(reusedWithTool.isError, "unexpected error: ${reusedWithTool.content}")
        assertTrue("tools=1;first=echoTool" in (reusedWithTool.content ?: ""), "was: ${reusedWithTool.content}")
        assertTrue(";sid=$taskSid;delta=true" in (reusedWithTool.content ?: ""), "was: ${reusedWithTool.content}")
        assertEquals(1, reusedWithTool.externalToolCalls)

        // switching the same conversation key to no tools drops the MCP session and stays tool-less across delta turns
        val withoutTools = client.chatCompletion(
            messages = listOf(sys, ChatMessage("user", "just reply")),
            tools = null,
        )
        assertFalse(withoutTools.isError, "unexpected error: ${withoutTools.content}")
        assertEquals("mcp:no-server-advertised", withoutTools.content)
        assertEquals(0, withoutTools.externalToolCalls)

        val deltaWithoutTools = client.chatCompletion(
            messages = listOf(
                sys,
                ChatMessage("user", "just reply"),
                ChatMessage("assistant", withoutTools.content),
                ChatMessage("user", "reply again"),
            ),
            tools = null,
        )
        assertFalse(deltaWithoutTools.isError, "unexpected error: ${deltaWithoutTools.content}")
        assertEquals("mcp:no-server-advertised", deltaWithoutTools.content)
        assertEquals(0, deltaWithoutTools.externalToolCalls)

        val withOtherTool = client.chatCompletion(
            messages = listOf(sys, ChatMessage("user", "do the other thing")),
            tools = schemasFor("otherTool"),
        )
        assertFalse(withOtherTool.isError, "unexpected error: ${withOtherTool.content}")
        assertTrue("tools=1;first=otherTool" in (withOtherTool.content ?: ""), "was: ${withOtherTool.content}")
        assertEquals(1, withOtherTool.externalToolCalls)
        assertEquals(
            listOf(
                "echoTool" to """{"msg":"hi"}""",
                "echoTool" to """{"msg":"hi"}""",
                "otherTool" to """{"msg":"hi"}""",
            ),
            executor.calls,
        )
    }

    @Test
    fun sessionRecreatesWithMcpOnceBridgeAttaches() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir, lane = "task")
        val sys = ChatMessage("system", "late bridge rules")

        McpToolBridge.detach()
        val beforeAttach = client.chatCompletion(
            messages = listOf(sys, ChatMessage("user", "turn one")),
            tools = schemasFor("echoTool"),
        )
        assertFalse(beforeAttach.isError, "unexpected error: ${beforeAttach.content}")
        assertEquals("mcp:no-server-advertised", beforeAttach.content)
        assertEquals(0, beforeAttach.externalToolCalls)

        McpToolBridge.attach(executor, port = server.address.port, authKey = "test-key")
        val afterAttach = client.chatCompletion(
            messages = listOf(
                sys,
                ChatMessage("user", "turn one"),
                ChatMessage("assistant", beforeAttach.content),
                ChatMessage("user", "turn two"),
            ),
            tools = schemasFor("echoTool"),
        )
        assertFalse(afterAttach.isError, "unexpected error: ${afterAttach.content}")
        assertTrue("tools=1;first=echoTool" in (afterAttach.content ?: ""), "was: ${afterAttach.content}")
        assertTrue(";delta=false" in (afterAttach.content ?: ""), "was: ${afterAttach.content}")
        assertEquals(1, afterAttach.externalToolCalls)
        assertEquals(listOf("echoTool" to """{"msg":"hi"}"""), executor.calls)
    }

    @Test
    fun withoutAcpExposeToolsNoMCPServerIsAdvertised() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = false,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir)
        val response = client.chatCompletion(
            messages = listOf(ChatMessage("user", "hi")),
            tools = schemasFor("echoTool"),
        )
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("mcp:no-server-advertised", response.content)
        assertEquals(0, response.externalToolCalls)
        assertTrue(executor.calls.isEmpty())
    }
}
