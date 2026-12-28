package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class AutoCollectMode : Mode {
    override val name = "autoCollect"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.autoCollect
    override val exclusive = true

    override fun shouldTrigger(agent: Agent): Boolean = findCollectableItemPos(agent) != null

    override suspend fun execute(agent: Agent) {
        val target = onMainThread { findCollectableItemPos(agent) } ?: return
        val result = agent.navigation.goTo(target, 10_000L)
        if (result == PathResult.FAILED || result == PathResult.TIMEOUT) {
            agent.navigation.recordTargetResult(target, result)
        }
    }

    private fun findCollectableItemPos(agent: Agent): net.minecraft.core.BlockPos? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        return world.entitiesForRendering()
            .filterIsInstance<ItemEntity>()
            .filter { item ->
                if (!item.isAlive || item.isRemoved || item.distanceToSqr(player) > 25.0) return@filter false
                val pos = item.blockPosition()
                if (agent.navigation.recentFailCount(pos) >= 2) return@filter false
                if (Hazards.isBurnHazard(world, pos) || Hazards.isBurnHazard(world, pos.below())) return@filter false
                hasRoomFor(player.inventory, item.item)
            }
            .minByOrNull { it.distanceToSqr(player) }
            ?.blockPosition()
    }

    private fun hasRoomFor(inv: Inventory, stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        for (i in 0 until 36) {
            val existing = inv.getItem(i)
            if (existing.isEmpty) return true
            if (ItemStack.isSameItemSameComponents(existing, stack) && existing.count < existing.maxStackSize) {
                return true
            }
        }
        return false
    }
}
