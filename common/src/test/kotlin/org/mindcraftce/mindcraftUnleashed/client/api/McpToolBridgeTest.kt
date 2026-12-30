package org.mindcraftce.mindcraftUnleashed.client.api

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

class McpToolBridgeTest {

    private class FakeExecutor(override val perTurnCap: Int = 2) : McpToolExecutor {
        val calls = mutableListOf<Pair<String, String>>()
        private val allTools = listOf("echoA", "echoB")

        override fun schemas(allowed: Set<String>?): List<ToolSchema> =
            allTools.filter { allowed == null || it in allowed }.map { name ->
                ToolSchema(function = ToolFunction(name, "test tool $name",
                    buildJsonObject { put("type", "object") }))
            }

        override suspend fun execute(name: String, argsJson: String): String {
            calls.add(name to argsJson)
            return "did:$name:$argsJson"
        }
    }

    private lateinit var executor: FakeExecutor
    private val allTools = setOf("echoA", "echoB")

    @BeforeEach
    fun setUp() {
        executor = FakeExecutor()
        McpToolBridge.attach(executor, port = 8081, authKey = "")
    }

    @AfterEach
    fun tearDown() = McpToolBridge.detach()

    private fun rpc(id: Int, method: String, params: String = "{}") =
        """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""

    private fun callTool(token: String, id: Int, name: String): String {
        val response = McpToolBridge.handleMessage(
            token,
            rpc(id, "tools/call", """{"name":"$name","arguments":{"msg":"hi"}}"""),
        )!!
        return response["result"]!!.jsonObject["content"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
    }

    @Test
    fun initializeNegotiatesProtocolVersion() {
        val window = McpToolBridge.openWindow(allTools)!!
        val known = McpToolBridge.handleMessage(
            window.token,
            rpc(1, "initialize", """{"protocolVersion":"2025-03-26"}"""),
        )!!
        assertEquals(
            "2025-03-26",
            known["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content,
        )

        val unknown = McpToolBridge.handleMessage(
            window.token,
            rpc(2, "initialize", """{"protocolVersion":"1999-01-01"}"""),
        )!!
        assertEquals(
            "2025-06-18",
            unknown["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun notificationsReturnNull() {
        val window = McpToolBridge.openWindow(allTools)!!
        assertNull(McpToolBridge.handleMessage(
            window.token,
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
        ))
    }

    @Test
    fun toolsListRespectsAllowedSet() {
        val window = McpToolBridge.openWindow(setOf("echoB"))!!
        val response = McpToolBridge.handleMessage(window.token, rpc(1, "tools/list"))!!
        val tools = response["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        assertEquals("echoB", tools[0].jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun toolsCallExecutesAndReturnsText() {
        val window = McpToolBridge.openWindow(allTools)!!
        val text = callTool(window.token, 1, "echoA")
        assertEquals("""did:echoA:{"msg":"hi"}""", text)
        assertEquals(1, window.executed)
        assertEquals(listOf("echoA" to """{"msg":"hi"}"""), executor.calls)
    }

    @Test
    fun ungrantedToolRefusedWithAvailableList() {
        val window = McpToolBridge.openWindow(setOf("echoA"))!!
        val text = callTool(window.token, 1, "echoB")
        assertTrue("not granted" in text && "echoA" in text, "was: $text")
        assertEquals(0, window.executed)
    }

    @Test
    fun callBudgetEnforcedPerWindow() {
        val window = McpToolBridge.openWindow(allTools)!!
        callTool(window.token, 1, "echoA")
        callTool(window.token, 2, "echoB")
        val third = callTool(window.token, 3, "echoA")
        assertTrue("budget" in third && "exhausted" in third, "was: $third")
        assertEquals(2, window.executed)
    }

    @Test
    fun closedWindowRejectsCalls() {
        val window = McpToolBridge.openWindow(allTools)!!
        McpToolBridge.closeWindow(window)
        val response = McpToolBridge.handleMessage(
            window.token,
            rpc(1, "tools/call", """{"name":"echoA","arguments":{}}"""),
        )!!
        assertTrue("expired" in response["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun unknownMethodReturnsMethodNotFound() {
        val window = McpToolBridge.openWindow(allTools)!!
        val response = McpToolBridge.handleMessage(window.token, rpc(1, "resources/list"))!!
        assertEquals("-32601", response["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
    }

    @Test
    @Timeout(20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun callQueuedFromAnEarlierPromptIsNotRun() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ran = CopyOnWriteArrayList<String>()
        McpToolBridge.attach(object : McpToolExecutor by executor {
            override fun forLane(lane: String) = this
            override suspend fun execute(name: String, argsJson: String): String {
                ran += name
                entered.countDown()
                release.await()
                return "ok"
            }
        }, port = 8081, authKey = "")
        val window = McpToolBridge.openWindow(allTools)!!
        val first = CompletableFuture.supplyAsync { callTool(window.token, 1, "echoA") }
        entered.await()
        val queued = CompletableFuture.supplyAsync { callTool(window.token, 2, "echoB") }
        while (window.running.get() < 2) Thread.sleep(5)
        McpToolBridge.pause(window)
        McpToolBridge.rearm(window)
        release.countDown()
        assertEquals("ok", first.get())
        assertTrue("window is closed" in queued.get())
        assertEquals(listOf("echoA"), ran)
    }

    @Test
    fun openWindowToolsScopedForPermissions() {
        val window = McpToolBridge.openWindow(setOf("echoA"))!!
        assertTrue(McpToolBridge.isOpenWindowTool("echoA"))
        assertTrue(!McpToolBridge.isOpenWindowTool("echoB"))
        McpToolBridge.closeWindow(window)
        assertTrue(!McpToolBridge.isOpenWindowTool("echoA"))
    }

    @Test
    fun emptyAllowedSetOpensNoWindow() {
        assertTrue(McpToolBridge.isAttached)
        assertNull(McpToolBridge.openWindow(emptySet()))
        McpToolBridge.detach()
        assertTrue(!McpToolBridge.isAttached)
        assertNull(McpToolBridge.openWindow(allTools))
    }

    @Test
    fun reattachingInvalidatesWindowsFromPreviousAttachment() {
        val oldWindow = McpToolBridge.openWindow(setOf("echoA"))!!
        assertTrue(McpToolBridge.isOpenWindowTool("echoA"))
        McpToolBridge.attach(FakeExecutor(), port = 8082, authKey = "new-key")
        assertTrue(!McpToolBridge.isOpenWindowTool("echoA"))
        assertTrue(!McpToolBridge.rearm(oldWindow))
        val listResp = McpToolBridge.handleMessage(oldWindow.token, rpc(1, "tools/list"))!!
        val err = listResp["error"]!!.jsonObject["message"]!!.jsonPrimitive.content.lowercase()
        assertTrue("expired" in err || "detached" in err, "was: $err")
    }
}
