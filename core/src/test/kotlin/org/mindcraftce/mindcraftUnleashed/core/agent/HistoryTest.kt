package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class HistoryTest {
    private val unused = object : LlmClient {
        override val providerName = "unused"
        override suspend fun chatCompletion(
            messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
            maxTokens: Int?, onToken: ((String) -> Unit)?
        ) = LlmResponse.EMPTY
    }

    private fun history() = History({ 1_000 }, AgentEvents()) { unused }
    private fun call(id: String) = ToolCall(id, function = FunctionCall("mine", "{}"))
    private fun roles(h: History) = h.getMessages().map { it.role + (it.toolCallId?.let { id -> ":$id" } ?: "") }

    @Test
    fun keepsPairedCalls() {
        val h = history()
        h.addUserMessage("Steve", "mine")
        h.addAssistantToolCall(call("a"))
        h.addToolResult("mine", "ok", "a")
        assertEquals(listOf("user", "assistant", "tool:a"), roles(h))
    }

    @Test
    fun dropsLateToolResult() {
        val h = history()
        h.addAssistantToolCall(call("a"))
        h.compactForRetask("old objective")
        h.addToolResult("mine", "finished late", "a")
        assertEquals(listOf("user"), roles(h))
    }

    @Test
    fun dropsUnansweredToolCall() {
        val h = history()
        h.addAssistantToolCall(call("a"))
        h.addUserMessage("dashboard", "aborted")
        assertEquals(listOf("user"), roles(h))
    }

    @Test
    fun keepsTextModeToolResultsWithoutIds() {
        val h = history()
        h.addAssistantMessage("!mine(\"stone\")")
        h.addToolResult("mine", "ok")
        assertEquals(listOf("assistant", "tool"), roles(h))
    }

    @Test
    fun foldsOldMessagesOnlyAtTurnBoundaries() {
        var summaries = 0
        val summarizer = object : LlmClient {
            override val providerName = "summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = LlmResponse("the bot mined stone", null, "stop", null).also { summaries++ }
        }
        val h = History({ 2 }, AgentEvents()) { summarizer }
        repeat(5) { h.addUserMessage("SYSTEM", "note $it") }
        assertEquals(0, summaries)
        assertEquals(5, h.getMessages().size)

        runBlocking { h.foldIfNeeded(midTurn = true) }
        assertEquals(0, summaries)

        runBlocking { h.foldIfNeeded() }
        assertEquals(1, summaries)
        val folded = h.getMessages()
        assertEquals("Previous conversation summary: the bot mined stone", folded.first().content)
        assertEquals(listOf("[SYSTEM]: note 3", "[SYSTEM]: note 4"), folded.drop(1).map { it.content })
    }

    @Test
    fun foldTrimsOlderToolResults() {
        val summarizer = object : LlmClient {
            override val providerName = "summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = LlmResponse("summary", null, "stop", null)
        }
        val h = History({ 16 }, AgentEvents()) { summarizer }
        repeat(20) {
            h.addAssistantToolCall(call("c$it"))
            h.addToolResult("mine", "Mined 3 stone ($it)\nline two\nline three: the long tail of it")
        }
        runBlocking { h.foldIfNeeded() }
        val results = h.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertEquals(8, results.size)
        assertTrue(results.take(2).all { it == "Mined 3 stone (${it.substringAfter('(').substringBefore(')')})\nline two ...(older result, trimmed)" })
        assertTrue(results.takeLast(6).all { it.endsWith("the long tail of it") })
    }

    @Test
    fun testCompactForRetaskSummarizesBlockers() {
        val h = history()
        h.addToolResult("craft", "Crafted 4 stick")
        h.addToolResult("obtain", ToolResult.blocked("obtain iron_pickaxe x1: INCOMPLETE (0/1)", "no iron_ore nearby", ToolCodes.INCOMPLETE))
        h.addToolResult("mine", ToolResult.failed("No reachable iron_ore nearby", ToolCodes.NOT_FOUND))
        assertEquals("obtain (blocked, incomplete): obtain iron_pickaxe x1: INCOMPLETE (0/1)", h.recentOutcomes(2).first().describe())
        assertEquals("obtain -> Blocker: no iron_ore nearby; mine -> No reachable iron_ore nearby", h.compactForRetask("get a pickaxe"))
        assertTrue(h.recentOutcomes(5).isEmpty())
        assertEquals("no actions completed", h.compactForRetask("next"))
    }

    @Test
    fun addAssistantReplyGroupsContent() {
        val h = history()
        h.addUserMessage("Steve", "mine and check")
        h.addAssistantReply("Working on it", listOf(call("a"), call("b")))
        h.addToolResult("mine", "ok1", "a")
        h.addToolResult("mine", "ok2", "b")

        val msgs = h.getMessages()
        assertEquals(listOf("user", "assistant", "tool:a", "tool:b"), roles(h))
        assertEquals("Working on it", msgs[1].content)
        assertEquals(listOf("a", "b"), msgs[1].toolCalls!!.map { it.id })
    }

    @Test
    fun addAssistantReplySkipsEmptyReplies() {
        val h = history()
        h.addAssistantReply("   ", emptyList())
        assertTrue(h.getMessages().isEmpty())

        h.addAssistantReply("plan", listOf(call("a"), call("b")))
        h.addToolResult("mine", "ok1", "a")
        assertTrue(h.getMessages().isEmpty())
    }

    @Test
    fun failedOrEmptySummaryStillTrimsAndStopsRetryingEveryStep() {
        var calls = 0
        var mode = "error"
        val summarizer = object : LlmClient {
            override val providerName = "flaky-summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                calls++
                return when (mode) {
                    "error" -> LlmResponse.error("HTTP 503")
                    "empty" -> LlmResponse("   ", null, "stop", null)
                    "throw" -> throw RuntimeException("connection reset")
                    "paused" -> LlmResponse(null, null, BudgetedLlmClient.PAUSED, null)
                    else -> LlmResponse("recovered summary", null, "stop", null)
                }
            }
        }
        val events = AgentEvents()
        val summaryEvents = mutableListOf<String>()
        events.subscribe { if (it.type == "llm_summary") summaryEvents += it.type }

        val h = History({ 2 }, events) { summarizer }
        h.restoreSummary("prior summary")

        // Error response trims old messages, keeps prior summary, and avoids retrying on next step
        repeat(5) { h.addUserMessage("SYSTEM", "err-$it") }
        runBlocking { h.foldIfNeeded() }
        assertEquals(1, calls)
        assertEquals("prior summary", h.getSummary())
        assertEquals(listOf("Previous conversation summary: prior summary", "[SYSTEM]: err-3", "[SYSTEM]: err-4"),
            h.getMessages().map { it.content })

        h.addUserMessage("SYSTEM", "err-5")
        runBlocking { h.foldIfNeeded() }
        assertEquals(1, calls, "Should not retry summary on every step after trimming")

        // Empty reply trims too
        mode = "empty"
        h.addUserMessage("SYSTEM", "empty-1")
        h.addUserMessage("SYSTEM", "empty-2")
        runBlocking { h.foldIfNeeded() }
        assertEquals(2, calls)
        assertEquals("prior summary", h.getSummary())
        assertEquals(listOf("Previous conversation summary: prior summary", "[SYSTEM]: empty-1", "[SYSTEM]: empty-2"),
            h.getMessages().map { it.content })

        // Thrown exception trims too
        mode = "throw"
        repeat(3) { h.addUserMessage("SYSTEM", "throw-$it") }
        runBlocking { h.foldIfNeeded() }
        assertEquals(3, calls)
        assertEquals("prior summary", h.getSummary())
        assertEquals(listOf("Previous conversation summary: prior summary", "[SYSTEM]: throw-1", "[SYSTEM]: throw-2"),
            h.getMessages().map { it.content })

        // Budget pause trims without emitting llm_summary
        val eventsBeforePause = summaryEvents.size
        mode = "paused"
        repeat(3) { h.addUserMessage("SYSTEM", "paused-$it") }
        runBlocking { h.foldIfNeeded() }
        assertEquals(4, calls)
        assertEquals(eventsBeforePause, summaryEvents.size)
        assertEquals("prior summary", h.getSummary())
        assertEquals(listOf("Previous conversation summary: prior summary", "[SYSTEM]: paused-1", "[SYSTEM]: paused-2"),
            h.getMessages().map { it.content })

        // Later successful summary updates normally
        mode = "ok"
        repeat(3) { h.addUserMessage("SYSTEM", "ok-$it") }
        runBlocking { h.foldIfNeeded() }
        assertEquals(5, calls)
        assertEquals("recovered summary", h.getSummary())
        assertEquals(listOf("Previous conversation summary: recovered summary", "[SYSTEM]: ok-1", "[SYSTEM]: ok-2"),
            h.getMessages().map { it.content })
    }

    @Test
    fun clearDuringFailedSummaryDoesNotTrimNewMessages() {
        lateinit var h: History
        val summarizer = object : LlmClient {
            override val providerName = "clearing-summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                h.clear()
                h.addUserMessage("Steve", "fresh task")
                return LlmResponse.error("HTTP 500")
            }
        }
        h = History({ 2 }, AgentEvents()) { summarizer }
        repeat(5) { h.addUserMessage("SYSTEM", "old-$it") }
        runBlocking { h.foldIfNeeded() }
        assertEquals(listOf("[Steve]: fresh task"), h.getMessages().map { it.content })
    }
}
