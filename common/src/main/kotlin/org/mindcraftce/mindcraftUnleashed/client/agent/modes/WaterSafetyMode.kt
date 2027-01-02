package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.delay
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

internal class StayAfloat(
    private val graceMs: Long = 1_000L,
    private val postControlSettleMs: Long = DEFAULT_POST_CONTROL_SETTLE_MS,
) {
    private var dryMs = -1L

    // null when done, otherwise if jump should be held
    fun tick(
        inWater: Boolean,
        onGround: Boolean,
        pathing: Boolean,
        nowMs: Long,
        drowning: Boolean = false,
        lastControlledMs: Long = -1L,
    ): Boolean? {
        if (onGround) return null
        if (pathing && !drowning) return null
        if (!drowning && lastControlledMs >= 0L && nowMs - lastControlledMs < postControlSettleMs) return null
        if (inWater) {
            dryMs = -1L
            return true
        }
        if (dryMs < 0) dryMs = nowMs
        return if (nowMs - dryMs >= graceMs) null else false
    }

    companion object {
        const val DEFAULT_POST_CONTROL_SETTLE_MS = 600L

        fun needed(
            inWater: Boolean,
            onGround: Boolean,
            pathing: Boolean,
            drowning: Boolean = false,
            nowMs: Long = 0L,
            lastControlledMs: Long = -1L,
            postControlSettleMs: Long = DEFAULT_POST_CONTROL_SETTLE_MS,
        ): Boolean {
            if (!inWater || onGround) return false
            if (pathing && !drowning) return false
            if (!drowning && lastControlledMs >= 0L && nowMs - lastControlledMs < postControlSettleMs) return false
            return true
        }

        fun isDrowning(underWater: Boolean, airSupply: Int, maxAirSupply: Int): Boolean =
            underWater && maxAirSupply > 0 && airSupply <= maxAirSupply / 3
    }
}

class WaterSafetyMode : Mode {
    override val name = "waterSafety"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.waterSafety
    override val runsWhileBusy = true
    override val survivalOnly = true
    override val cooldownMs = 2_000L

    private companion object {
        val MOVEMENT_ACTIONS = setOf("huntEntity", "flee", "kite")
    }

    private fun isMovementControlled(agent: Agent): Boolean =
        agent.navigation.isControllingMovement ||
            agent.modeRunner.isEscaping ||
            agent.actionManager.currentAction in MOVEMENT_ACTIONS

    private fun isEmergencyDrowning(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        return StayAfloat.isDrowning(player.isUnderWater, player.airSupply, player.maxAirSupply) &&
            !agent.navigation.isPathing &&
            !agent.modeRunner.isEscaping
    }

    override fun shouldTrigger(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val controlled = isMovementControlled(agent)
        return StayAfloat.needed(
            inWater = player.isInWater,
            onGround = player.onGround(),
            pathing = controlled,
            drowning = isEmergencyDrowning(agent),
            nowMs = System.currentTimeMillis(),
            lastControlledMs = agent.navigation.lastMovementControlMs,
        )
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val jump = agent.client.options.keyJump
        val afloat = StayAfloat()
        var holdingJump = false
        try {
            while (true) {
                val keepGoing = onMainThread {
                    val current = agent.client.player
                    if (current == null || current !== player || current.isRemoved || current.isDeadOrDying) {
                        if (holdingJump) {
                            jump.isDown = false
                            holdingJump = false
                        }
                        return@onMainThread false
                    }
                    val now = System.currentTimeMillis()
                    val controlled = isMovementControlled(agent)
                    val desired = afloat.tick(
                        inWater = current.isInWater,
                        onGround = current.onGround(),
                        pathing = controlled,
                        nowMs = now,
                        drowning = isEmergencyDrowning(agent),
                        lastControlledMs = agent.navigation.lastMovementControlMs,
                    )
                    if (desired == null) {
                        if (holdingJump) {
                            val manualTakeover = agent.modeRunner.isEscaping ||
                                agent.actionManager.currentAction in MOVEMENT_ACTIONS
                            if (!manualTakeover) jump.isDown = false
                            holdingJump = false
                        }
                        return@onMainThread false
                    }

                    if (desired) {
                        jump.isDown = true
                        holdingJump = true
                    } else if (holdingJump) {
                        // release once when surfacing without stomping other jump callers during dry grace
                        jump.isDown = false
                        holdingJump = false
                    }
                    true
                }
                if (!keepGoing) break
                delay(50)
            }
        } finally {
            if (holdingJump) cleanup { onMainThread { jump.isDown = false } }
        }
    }
}
