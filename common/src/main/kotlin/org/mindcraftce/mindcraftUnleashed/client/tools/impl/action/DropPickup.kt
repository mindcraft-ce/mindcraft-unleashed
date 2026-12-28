package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult

object DropPickup {
    private const val SETTLE_MS = 600L
    private const val WALK_MS = 10_000L
    private const val MAX_DROPS = 6

    suspend fun collect(agent: Agent, radius: Double, center: Vec3? = null, match: (ItemEntity) -> Boolean = { true }): Int {
        delay(SETTLE_MS)
        val player = agent.client.player ?: return 0
        val items = onMainThread {
            val c = center ?: player.position()
            agent.client.level?.entitiesForRendering()
                ?.filterIsInstance<ItemEntity>()
                ?.filter { !it.isRemoved && it.position().distanceToSqr(c) <= radius * radius && match(it) }
                ?.sortedBy { it.distanceToSqr(player) }
                ?.take(MAX_DROPS)
        } ?: return 0
        var picked = 0
        for (item in items) {
            val pos = onMainThread { if (item.isRemoved) null else item.blockPosition() } ?: continue
            val res = agent.navigation.goTo(pos, WALK_MS)
            if (res == PathResult.CANCELLED) break
            if (res != PathResult.SUCCESS && onMainThread { !item.isRemoved }) continue
            if (awaitUntil(1_500, 100) { onMainThread { item.isRemoved } }) picked++
        }
        return picked
    }
}
