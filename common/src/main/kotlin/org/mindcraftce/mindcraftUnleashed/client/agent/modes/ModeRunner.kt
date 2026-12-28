package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.CANCEL_GRACE_MS
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import java.util.concurrent.ConcurrentHashMap

internal object ModeArbitration {
    // lower index = higher priority, lower exclusive modes yield
    fun canStart(candidatePriority: Int, candidateExclusive: Boolean, activeExclusivePriorities: Collection<Int>): Boolean {
        if (!candidateExclusive) return true
        return activeExclusivePriorities.none { it <= candidatePriority }
    }

    fun toPreempt(candidatePriority: Int, candidateExclusive: Boolean, activeExclusivePriorities: Collection<Int>): List<Int> {
        if (!candidateExclusive) return emptyList()
        return activeExclusivePriorities.filter { it > candidatePriority }
    }
}

class ModeRunner(private val agent: Agent) {
    private val modes = mutableListOf<Mode>()
    private var tickCounter = 0
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val lastTriggeredMs = mutableMapOf<String, Long>()

    val isRunning: Boolean get() = activeJobs.values.any { !it.isCompleted }
    val isEscaping: Boolean get() = modes.any { it.isEscaping && activeJobs[it.name]?.let { j -> !j.isCompleted } == true }

    init {
        modes.add(WaterSafetyMode())
        modes.add(DangerAvoidanceMode())
        modes.add(SelfDefenseMode())
        modes.add(AutoEatMode())
        modes.add(NightSafetyMode())
        modes.add(TorchPlaceMode())
        modes.add(AutoCollectMode())
        // last: gearing up yields to every safety mode (one mode fires per check)
        modes.add(EquipGearMode())
    }

    fun tick() {
        val player = agent.client.player
        val invulnerableMode = player != null && (player.isCreative || player.isSpectator)
        val busy = agent.actionManager.isBusy
        val now = System.currentTimeMillis()
        val activeExclusive = activeExclusivePriorities()

        for ((index, mode) in modes.withIndex()) {
            if (!mode.urgent || !mode.isEnabled(agent.config.behavior)) continue
            if (invulnerableMode && mode.survivalOnly) continue
            if (busy && !mode.runsWhileBusy) continue
            if (activeJobs[mode.name]?.let { !it.isCompleted } == true) continue
            if (now - (lastTriggeredMs[mode.name] ?: 0L) < cooldownFor(mode)) continue
            if (!ModeArbitration.canStart(index, mode.exclusive, activeExclusive)) continue
            if (mode.isUrgentCondition(agent)) {
                trigger(index, mode, now, activeExclusive)
                return
            }
        }

        if (++tickCounter % agent.config.behavior.modeCheckIntervalTicks.coerceAtLeast(1) != 0) return

        for ((index, mode) in modes.withIndex()) {
            if (!mode.isEnabled(agent.config.behavior)) continue
            if (invulnerableMode && mode.survivalOnly) continue
            if (busy && !mode.runsWhileBusy) continue
            if (activeJobs[mode.name]?.let { !it.isCompleted } == true) continue
            if (now - (lastTriggeredMs[mode.name] ?: 0L) < cooldownFor(mode)) continue
            if (!ModeArbitration.canStart(index, mode.exclusive, activeExclusive)) continue
            if (mode.shouldTrigger(agent)) {
                trigger(index, mode, now, activeExclusive)
                break
            }
        }
    }

    suspend fun awaitSafetyIdle(timeoutMs: Long = 12_000L) {
        val escaping = modes.filter { it.isEscaping }.mapNotNull { activeJobs[it.name] }.filter { !it.isCompleted }
        if (escaping.isEmpty()) return
        withTimeoutOrNull(timeoutMs) { escaping.forEach { it.join() } }
    }

    suspend fun cancelSelfDefenseAndAwait(timeoutMs: Long = CANCEL_GRACE_MS) {
        val job = activeJobs["selfDefense"]?.takeIf { !it.isCompleted } ?: return
        job.cancel()
        withTimeoutOrNull(timeoutMs) { job.join() }
    }

    fun reset() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        modes.forEach { it.reset() }
        lastTriggeredMs.clear()
    }

    fun shutdown() {
        reset()
        scope.cancel()
    }

    private fun activeExclusivePriorities(): List<Int> =
        modes.indices.filter { i -> modes[i].exclusive && activeJobs[modes[i].name]?.let { !it.isCompleted } == true }

    private fun trigger(index: Int, mode: Mode, now: Long, activeExclusive: List<Int>) {
        val preempted = ModeArbitration.toPreempt(index, mode.exclusive, activeExclusive)
            .mapNotNull { lower -> activeJobs[modes[lower].name]?.takeIf { !it.isCompleted } }
        preempted.forEach { it.cancel() }
        lastTriggeredMs[mode.name] = now
        BrainEventBus.emit("mode_triggered", mapOf("mode_name" to mode.name))
        activeJobs[mode.name] = scope.launch {
            if (preempted.isNotEmpty()) {
                withTimeoutOrNull(CANCEL_GRACE_MS) { preempted.forEach { it.join() } }
            }
            mode.execute(agent)
        }
    }

    private fun cooldownFor(mode: Mode): Long =
        if (mode.cooldownMs >= 0) mode.cooldownMs else agent.config.behavior.modeCooldownMs

}
