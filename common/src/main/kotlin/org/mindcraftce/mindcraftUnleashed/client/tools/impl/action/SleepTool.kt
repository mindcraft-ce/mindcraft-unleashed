package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.tags.ItemTags
import net.minecraft.world.attribute.BedRule
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.level.Level
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object SleepTool : Tool {
    override val name = "sleep"
    override val description = "Sleep through the night in the nearest bed, placing one from the inventory if none is nearby. Records your new respawn bed anchor."
    override val parameters = emptyList<ToolParameter>()
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val checkError = onMainThread {
            val p = agent.client.player ?: return@onMainThread "Not connected"
            val w = agent.client.level ?: return@onMainThread "Not connected"
            val bedRule = w.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, p.blockPosition())
            if (bedRule.canSleep() == BedRule.Rule.NEVER || w.dimension() == Level.NETHER || w.dimension() == Level.END) {
                return@onMainThread "Cannot sleep in ${agent.currentDimension()}: beds explode or cannot be used in this dimension."
            }
            val time = agent.worldReader.getTimeOfDay() % 24000
            if (!w.isThundering && (time < 12000 || time >= 23000)) {
                return@onMainThread "Can only sleep at night or during a thunderstorm (current time: ${agent.worldReader.getTimeOfDayName()})"
            }
            null
        }
        if (checkError != null) return checkError

        val hadExistingBed = agent.worldReader.findNearestBlockWhere(32) { it.`is`(BlockTags.BEDS) }
        val placedCarried = hadExistingBed == null
        val bedPos = hadExistingBed
            ?: placeCarriedBed(agent)
            ?: return "No bed within 32 blocks, and no bed in the inventory (or no flat 2-block spot beside you) to place"
        val navResult = agent.navigation.goNear(bedPos, 2)
        if (navResult == PathResult.CANCELLED) {
            return "Navigation to bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z}) was cancelled"
        }
        if (navResult == PathResult.FAILED || navResult == PathResult.TIMEOUT) {
            return "Could not reach bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z})"
        }

        val prevAnchor = agent.memoryBank.world.respawnAnchor()
        agent.blockInteraction.interact(bedPos)
        if (awaitUntil(3000, intervalMs = 200) { onMainThread { agent.client.player?.isSleeping == true } }) {
            val worldBed = WorldPos(bedPos.x, bedPos.y, bedPos.z, agent.currentDimension())
            val anchor = agent.memoryBank.world.setRespawn(worldBed, "bed")
            val respawnNote = when {
                anchor.isAtHome -> " (respawn anchored at home)"
                prevAnchor?.isAtHome == true && !anchor.isAtHome ->
                    " (NOTE: respawn moved away from home to this field bed; breaking it resets respawn to world spawn until you sleep at home again)"
                placedCarried ->
                    " (placed travel bed; respawn is now here)"
                else -> ""
            }
            return "Sleeping in bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z})$respawnNote"
        }

        return "Interacted with bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z}) but could not sleep (monsters may be nearby)"
    }

    private suspend fun placeCarriedBed(agent: Agent): BlockPos? {
        val candidates = onMainThread {
            val player = agent.client.player ?: return@onMainThread null
            val world = agent.client.level ?: return@onMainThread null
            val bedId = player.inventory.nonEmptyStacks()
                .firstOrNull { it.index < 36 && it.value.`is`(ItemTags.BEDS) }?.value?.itemId
                ?: return@onMainThread null
            fun free(p: BlockPos) = world.getBlockState(p).isAir && world.getBlockState(p.below()).isFaceSturdy(world, p.below(), Direction.UP)
            val base = player.blockPosition()
            val feet = Direction.Plane.HORIZONTAL.mapNotNull { dir ->
                val foot = base.relative(dir)
                if (free(foot) && free(foot.relative(dir))) foot else null
            }
            bedId to feet
        } ?: return null
        val (bedId, feet) = candidates
        val world = agent.client.level ?: return null
        for (foot in feet) {
            val placed = agent.inventoryOps.withTemporaryItem(bedId) {
                // placeBlock aims at the foot so facing puts the head on the 2nd block
                agent.blockInteraction.placeBlock(foot) && onMainThread { world.getBlockState(foot).`is`(BlockTags.BEDS) }
            }
            if (placed == true) return foot
        }
        return null
    }
}
