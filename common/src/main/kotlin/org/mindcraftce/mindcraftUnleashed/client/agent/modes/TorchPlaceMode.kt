package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

internal object TorchPlacement {
    fun canPlaceTorch(
        lightLevel: Int,
        posIsAir: Boolean,
        hasFloorOrWallSupport: Boolean,
        hasTorch: Boolean,
        inventoryMenuOpen: Boolean,
        navigationControlling: Boolean,
    ): Boolean = lightLevel < 7 &&
        posIsAir &&
        hasFloorOrWallSupport &&
        hasTorch &&
        inventoryMenuOpen &&
        !navigationControlling
}

class TorchPlaceMode : Mode {
    override val name = "torchPlace"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.torchPlace
    override val exclusive = true

    override fun shouldTrigger(agent: Agent): Boolean = checkPlacement(agent) != null

    override suspend fun execute(agent: Agent) {
        val pos = onMainThread { checkPlacement(agent) } ?: return
        agent.inventoryOps.withTemporaryItem(TORCH, requireInventoryMenu = true) {
            agent.blockInteraction.placeBlock(pos)
        }
    }

    private fun checkPlacement(agent: Agent): BlockPos? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        val pos = player.blockPosition()
        val ok = TorchPlacement.canPlaceTorch(
            lightLevel = agent.worldReader.getLightLevel(pos),
            posIsAir = world.getBlockState(pos).isAir,
            hasFloorOrWallSupport = hasTorchSupport(world, pos),
            hasTorch = agent.inventoryOps.findItem(TORCH) != null,
            inventoryMenuOpen = player.containerMenu === player.inventoryMenu,
            navigationControlling = agent.navigation.isControllingMovement,
        )
        return if (ok) pos else null
    }

    private fun hasTorchSupport(world: Level, pos: BlockPos): Boolean =
        SUPPORT_DIRECTIONS.any { dir ->
            val neighbor = pos.relative(dir)
            val state = world.getBlockState(neighbor)
            !state.isAir && state.fluidState.isEmpty && state.isFaceSturdy(world, neighbor, dir.opposite)
        }

    private companion object {
        val TORCH: Identifier = Identifier.parse("torch")
        val SUPPORT_DIRECTIONS = listOf(
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
        )
    }
}
