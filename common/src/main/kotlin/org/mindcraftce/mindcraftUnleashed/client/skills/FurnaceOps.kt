package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

// smelting in an already-open furnace (Crafting finds/places it and crafts planks)
class FurnaceOps(private val client: Minecraft) {

    suspend fun smeltAt(
        player: LocalPlayer,
        handler: AbstractFurnaceMenu,
        furnacePos: BlockPos,
        itemId: Identifier,
        count: Int,
        reservedFuel: Map<String, Int> = emptyMap()
    ): SmeltResult {
        val syncId = handler.containerId
        suspend fun click(slot: Int, action: ContainerInput) {
            onMainThread { client.gameMode?.handleContainerInput(syncId, slot, 0, action, player) }
        }

        suspend fun returnCarried(preferredSlot: Int?) {
            if (onMainThread { handler.carried.isEmpty }) return
            if (preferredSlot != null) {
                click(preferredSlot, ContainerInput.PICKUP)
                delay(50)
            }
            if (onMainThread { handler.carried.isEmpty }) return
            val emptySlot = onMainThread { INVENTORY.firstOrNull { handler.slots[it].item.isEmpty } } ?: return
            click(emptySlot, ContainerInput.PICKUP)
            delay(50)
        }

        var lastPickedSlot: Int? = null
        try {
            if (onMainThread { handler.slots[FUEL].item.isEmpty } && !placeFuel(handler, player, reservedFuel)) {
                return SmeltResult(false, 0, "No fuel in inventory (need coal, planks, logs, etc.)")
            }
            val source = onMainThread { handler.findSlot(itemId, INVENTORY) }
                ?: return SmeltResult(false, 0, "No '${itemId.path}' in inventory to smelt")

            lastPickedSlot = source
            click(source, ContainerInput.PICKUP)
            delay(100)
            click(INPUT, ContainerInput.PICKUP)
            delay(100)
            returnCarried(source)

            // plain furnaces do ~10s/item, break if nothing finishes for 12s
            val deadline = System.currentTimeMillis() + 15_000 + count * 10_500L
            var lastCollect = System.currentTimeMillis()
            var smelted = 0
            while (System.currentTimeMillis() < deadline && smelted < count) {
                delay(1000)
                if (onMainThread { player.containerMenu !== handler }) break
                val outputBefore = onMainThread { handler.slots[OUTPUT].item.count }
                if (outputBefore > 0) {
                    click(OUTPUT, ContainerInput.QUICK_MOVE)
                    delay(100)
                    val outputAfter = onMainThread { handler.slots[OUTPUT].item.count }
                    val taken = (outputBefore - outputAfter).coerceAtLeast(0)
                    if (taken > 0) {
                        smelted += taken
                        lastCollect = System.currentTimeMillis()
                    }
                } else if (onMainThread { handler.slots[INPUT].item.isEmpty }) {
                    break
                }
                if (System.currentTimeMillis() - lastCollect > 12_000) break
            }

            val remainingBefore = onMainThread { handler.slots[OUTPUT].item.count }
            if (remainingBefore > 0) {
                click(OUTPUT, ContainerInput.QUICK_MOVE)
                delay(100)
                val remainingAfter = onMainThread { handler.slots[OUTPUT].item.count }
                smelted += (remainingBefore - remainingAfter).coerceAtLeast(0)
            }

            return if (smelted > 0)
                SmeltResult(true, smelted, "Smelted $smelted ${itemId.path} (furnace at ${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z})")
            else
                SmeltResult(false, 0, "Smelting produced no output: wrong input or not enough fuel")
        } finally {
            cleanup {
                // skip cleanup if disconnected or another menu replaced this one
                if (onMainThread { client.player === player && player.containerMenu === handler }) {
                    returnCarried(lastPickedSlot)
                    for (slot in listOf(INPUT, FUEL)) {
                        if (onMainThread { !handler.slots[slot].item.isEmpty }) {
                            click(slot, ContainerInput.QUICK_MOVE)
                            delay(50)
                        }
                    }
                    delay(50)
                    onMainThread { if (player.containerMenu === handler) player.closeContainer() }
                }
            }
        }
    }

    // place fuel directly into FUEL (slot 1) via PICKUP — QUICK_MOVE sends smeltable logs into INPUT (slot 0)
    private suspend fun placeFuel(
        handler: AbstractFurnaceMenu,
        player: LocalPlayer,
        reservedFuel: Map<String, Int>
    ): Boolean {
        val inv = onMainThread { InventorySnapshot.takeByPath(player) }
        for (fuelName in FuelPolicy.preferenceOrder(inv, reservedFuel)) {
            val source = onMainThread { handler.findSlot(Identifier.parse(fuelName), INVENTORY) } ?: continue
            try {
                onMainThread { client.gameMode?.handleContainerInput(handler.containerId, source, 0, ContainerInput.PICKUP, player) }
                delay(80)
                onMainThread { client.gameMode?.handleContainerInput(handler.containerId, FUEL, 0, ContainerInput.PICKUP, player) }
                delay(100)
            } finally {
                cleanup {
                    if (onMainThread { client.player === player && player.containerMenu === handler && !handler.carried.isEmpty }) {
                        onMainThread { client.gameMode?.handleContainerInput(handler.containerId, source, 0, ContainerInput.PICKUP, player) }
                        delay(50)
                    }
                }
            }
            if (onMainThread { !handler.slots[FUEL].item.isEmpty }) return true
        }
        return false
    }

    private companion object {
        const val INPUT = 0
        const val FUEL = 1
        const val OUTPUT = 2
        val INVENTORY = 3..38
    }
}
