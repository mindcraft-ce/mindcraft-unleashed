package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import java.nio.file.Files
import java.nio.file.Path

@Timeout(90)
class LlmRosterTest {

    private class NoopMeter : SpendMeter {
        override val paused = false
        override fun record(costUsd: Double?, tokens: Int) {}
    }

    private fun fakeAcpConfig(tempDir: Path, logFile: Path, model: String = "m1"): LlmConfig {
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        return LlmConfig(
            provider = "acp",
            model = model,
            acpCommand = "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent count --log \"$logFile\"",
            acpCwd = tempDir.toString(),
            timeoutSeconds = 30,
        )
    }

    private fun isPidAlive(pid: Long): Boolean =
        ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    @Test
    fun settingsReloadClosesRetiredAcpClientsAndKeepsUnchangedOnes(@TempDir tempDir: Path) = runBlocking {
        val brainLog = tempDir.resolve("brain.log")
        val taskLog = tempDir.resolve("task.log")
        val routerLog = tempDir.resolve("router.log")

        val config = MindcraftConfig(
            llm = fakeAcpConfig(tempDir, brainLog, model = "brain-v1"),
            taskLlm = fakeAcpConfig(tempDir, taskLog, model = "task-v1"),
            modelSelection = ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig(
                        id = "fast",
                        enabled = true,
                        llm = fakeAcpConfig(tempDir, routerLog, model = "fast-v1"),
                    )
                ),
            ),
        )
        val roster = LlmRoster(
            config = config,
            botName = "RosterTestBot",
            budget = NoopMeter(),
            wrap = { client, _, _ -> client },
            withProfile = { it },
            frameSource = { null },
        )

        var current = roster.build(null)
        try {
            val brainReply = current.brain.chatCompletion(listOf(ChatMessage("system", "brain"), ChatMessage("user", "MARKER_B1")))
            val taskReply = current.task.chatCompletion(listOf(ChatMessage("system", "task"), ChatMessage("user", "MARKER_T1")))
            val routerReply = current.router.clientFor(TaskDirective("do thing", modelId = "fast"))
                .chatCompletion(listOf(ChatMessage("system", "router"), ChatMessage("user", "MARKER_R1")))

            val brainPid1 = brainReply.content!!.substringAfter("pid=").substringBefore(";").toLong()
            val taskPid1 = taskReply.content!!.substringAfter("pid=").substringBefore(";").toLong()
            val routerPid1 = routerReply.content!!.substringAfter("pid=").substringBefore(";").toLong()

            assertTrue(isPidAlive(brainPid1))
            assertTrue(isPidAlive(taskPid1))
            assertTrue(isPidAlive(routerPid1))

            // change brain settings; taskLlm stays identical, router is rebuilt
            config.llm = fakeAcpConfig(tempDir, brainLog, model = "brain-v2")
            val prev = current
            val next = roster.build(prev)
            current = next
            prev.closeRetired(keeping = next)

            // retired brain & router clients were closed and their subprocesses terminated
            assertFalse(isPidAlive(brainPid1), "old brain ACP process $brainPid1 should be terminated")
            assertFalse(isPidAlive(routerPid1), "old router ACP process $routerPid1 should be terminated")
            // unchanged taskBase stays alive and continues reusing its session
            assertTrue(isPidAlive(taskPid1), "unchanged task ACP process $taskPid1 should stay alive")

            val taskNext = current.task.chatCompletion(listOf(
                ChatMessage("system", "task"),
                ChatMessage("user", "MARKER_T1"),
                ChatMessage("assistant", taskReply.content),
                ChatMessage("user", "MARKER_T2"),
            ))
            val taskPid2 = taskNext.content!!.substringAfter("pid=").substringBefore(";").toLong()
            assertEquals(taskPid1, taskPid2)
            assertTrue("sessions=1;" in taskNext.content && "open=1;closed=0;" in taskNext.content, taskNext.content)

            // new brain starts a fresh process
            val brainReply2 = current.brain.chatCompletion(listOf(ChatMessage("system", "brain"), ChatMessage("user", "MARKER_B2")))
            val brainPid2 = brainReply2.content!!.substringAfter("pid=").substringBefore(";").toLong()
            assertNotEquals(brainPid1, brainPid2)

            // shutdown closes all remaining clients and terminates all remaining subprocesses
            current.closeAll()
            assertFalse(isPidAlive(taskPid1), "task ACP process $taskPid1 should exit on closeAll")
            assertFalse(isPidAlive(brainPid2), "brain ACP process $brainPid2 should exit on closeAll")

            val brainEvents = Files.readAllLines(brainLog).filter { it.isNotBlank() }
            assertTrue("new:sess_fake_1" in brainEvents, "brainEvents: $brainEvents")
            val routerEvents = Files.readAllLines(routerLog).filter { it.isNotBlank() }
            assertTrue("new:sess_fake_1" in routerEvents, "routerEvents: $routerEvents")
        } finally {
            current.closeAll()
        }
    }

    @Test
    fun settingsReloadClosesRetiredRouterSessionOnSharedTaskConnection(@TempDir tempDir: Path) = runBlocking {
        val sharedLog = tempDir.resolve("shared-task.log")
        val config = MindcraftConfig(
            llm = fakeAcpConfig(tempDir, tempDir.resolve("b.log"), model = "brain-v1"),
            taskLlm = fakeAcpConfig(tempDir, sharedLog, model = "task-v1"),
            modelSelection = ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig(
                        id = "fast",
                        enabled = true,
                        // same acpCommand & lane="task" as taskLlm -> shares one AcpConnection
                        llm = fakeAcpConfig(tempDir, sharedLog, model = "fast-v1"),
                    )
                ),
            ),
        )
        val roster = LlmRoster(
            config = config,
            botName = "SharedRosterBot",
            budget = NoopMeter(),
            wrap = { client, _, _ -> client },
            withProfile = { it },
            frameSource = { null },
        )

        var current = roster.build(null)
        try {
            val taskReply = current.task.chatCompletion(listOf(ChatMessage("system", "task"), ChatMessage("user", "MARKER_T1")))
            val routerReply = current.router.clientFor(TaskDirective("do thing", modelId = "fast"))
                .chatCompletion(listOf(ChatMessage("system", "router"), ChatMessage("user", "MARKER_R1")))
            val taskPid = taskReply.content!!.substringAfter("pid=").substringBefore(";").toLong()
            val routerPid = routerReply.content!!.substringAfter("pid=").substringBefore(";").toLong()
            assertEquals(taskPid, routerPid, "task and task router should share the same lane connection")
            assertTrue("open=2;closed=0;" in routerReply.content, routerReply.content)

            // rebuild roster (e.g. brain changed): taskBase is kept, old router client is retired
            config.llm = fakeAcpConfig(tempDir, tempDir.resolve("b.log"), model = "brain-v2")
            val prev = current
            val next = roster.build(prev)
            current = next
            prev.closeRetired(keeping = next)

            // wait briefly for async session/close to be processed on the still-live shared connection
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                if ("close:sess_fake_2" in Files.readAllLines(sharedLog)) break
                Thread.sleep(25)
            }
            assertTrue("close:sess_fake_2" in Files.readAllLines(sharedLog), Files.readAllLines(sharedLog).toString())
            assertTrue(isPidAlive(taskPid), "shared task connection must stay alive for kept taskBase")

            // kept taskBase still reuses sess_fake_1 and sees open=1, closed=1
            val taskNext = current.task.chatCompletion(listOf(
                ChatMessage("system", "task"),
                ChatMessage("user", "MARKER_T1"),
                ChatMessage("assistant", taskReply.content),
                ChatMessage("user", "MARKER_T2"),
            ))
            assertTrue("sessions=2;" in taskNext.content!! && "open=1;closed=1;" in taskNext.content, taskNext.content)

            current.closeAll()
            assertFalse(isPidAlive(taskPid), "shared task process should exit on closeAll")
        } finally {
            current.closeAll()
        }
    }
}
