package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object EatTool : Tool {
    override val name = "eat"
    override val description = "Eat food from your inventory"
    override val parameters = emptyList<ToolParameter>()
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val player = agent.client.player ?: return "Not connected"
        val foodInfo = onMainThread {
            val foodSlot = agent.inventoryOps.findFood() ?: return@onMainThread null
            val foodName = BuiltInRegistries.ITEM.getKey(player.inventory.getItem(foodSlot).item).path
            foodName to player.foodData.foodLevel
        } ?: return "No food fit to eat now (raw chicken and rotten flesh only when starving; " +
            "pufferfish, spider eyes and poisonous potatoes never). Cook raw meat in a furnace first."
        val (foodName, hungerBefore) = foodInfo
        val ate = agent.inventoryOps.eatOnce()
        val hungerAfter = onMainThread { player.foodData.foodLevel }
        if (!ate) return "Could not eat $foodName right now (hunger at $hungerAfter/20; may be full or interrupted)"
        val hungerGain = hungerAfter - hungerBefore

        return if (hungerGain > 0) "Ate $foodName (+$hungerGain hunger, now $hungerAfter/20)"
        else "Ate $foodName (hunger unchanged at $hungerAfter/20)"
    }
}
