package org.mindcraftce.mindcraftUnleashed.client.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

class EndpointProbeTest {
    private class Meter(override var paused: Boolean = false) : SpendMeter {
        var tokens = 0
        override fun record(costUsd: Double?, tokens: Int) { this.tokens += tokens }
    }

    private fun client(response: LlmResponse, seen: MutableList<LlmConfig>? = null): (LlmConfig) -> LlmClient = { cfg ->
        seen?.add(cfg)
        object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = response
        }
    }

    private val config = LlmConfig(provider = "openrouter", model = "m", apiKey = "sk-very-secret", maxTokens = 8192, maxRetries = 3)

    @Test
    fun successfulProbeRecordsUsage() = runBlocking {
        val meter = Meter()
        val seen = mutableListOf<LlmConfig>()
        val out = EndpointProbe.run(config, meter, client(LlmResponse("OK", null, "stop", Usage(promptTokens = 12, completionTokens = 1)), seen))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean)
        assertEquals("OK", out["reply"]!!.jsonPrimitive.content)
        assertEquals(13, meter.tokens)
        assertEquals(EndpointProbe.MAX_TOKENS, seen.single().maxTokens)
        assertEquals(0, seen.single().maxRetries)
    }

    @Test
    fun redactsApiKeyInErrors() = runBlocking {
        val err = EndpointProbe.run(config, Meter(), client(LlmResponse("HTTP 401: bad key sk-very-secret", null, "error", null)))
        assertFalse(err["ok"]!!.jsonPrimitive.boolean)
        assertEquals("HTTP 401: bad key ***", err["error"]!!.jsonPrimitive.content)

        val calls = mutableListOf<LlmConfig>()
        val paused = EndpointProbe.run(config, Meter(paused = true), client(LlmResponse("OK", null, "stop", null), calls))
        assertFalse(paused["ok"]!!.jsonPrimitive.boolean)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun closesClientOnSuccessErrorAndCancellation() = runBlocking {
        val closed = AtomicInteger(0)
        val seen = mutableListOf<LlmConfig>()
        fun closeableClient(body: suspend () -> LlmResponse): (LlmConfig) -> LlmClient = { cfg ->
            seen.add(cfg)
            object : LlmClient, AutoCloseable {
                override val providerName = "fake"
                override suspend fun chatCompletion(
                    messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
                ) = body()
                override fun close() { closed.incrementAndGet() }
            }
        }

        val ok = EndpointProbe.run(config, Meter(), closeableClient { LlmResponse("OK", null, "stop", null) })
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean)
        assertEquals(1, closed.get())
        assertFalse(seen.single().acpReuseSession)

        val err = EndpointProbe.run(config, Meter(), closeableClient { error("boom") })
        assertFalse(err["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, closed.get())

        val cancelled = runCatching {
            EndpointProbe.run(config, Meter(), closeableClient { throw CancellationException("cancelled") })
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(3, closed.get())
    }

    @Test
    fun acpProbeClosesSessionAndTerminatesSubprocess(@TempDir tempDir: Path) = runBlocking {
        val log = tempDir.resolve("probe.log")
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        val acpConfig = LlmConfig(
            provider = "acp",
            acpCommand = "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent count --log \"$log\"",
            acpCwd = tempDir.toString(),
            timeoutSeconds = 30,
        )

        val out = EndpointProbe.run(acpConfig, Meter())
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        val reply = out["reply"]!!.jsonPrimitive.content
        val pid = reply.substringAfter("pid=").substringBefore(";").toLong()

        val events = Files.readAllLines(log).filter { it.isNotBlank() }
        assertEquals(listOf("new:sess_fake_1", "close:sess_fake_1"), events)
        assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "probe ACP subprocess $pid should exit after probe")
    }
}
