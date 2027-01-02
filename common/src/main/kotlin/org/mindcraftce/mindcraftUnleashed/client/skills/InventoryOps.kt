package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.level.block.Block
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

class InventoryOps(private val client: Minecraft) {

    private fun stacks() = client.player?.inventory?.nonEmptyStacks().orEmpty()

    private fun bagStacks() = stacks().filter { it.index < 36 }

    fun findItem(itemId: Identifier): Int? = bagStacks().firstOrNull { it.value.itemId == itemId }?.index

    fun countItem(itemId: Identifier): Int = stacks().filter { it.value.itemId == itemId }.sumOf { it.value.count }

    fun findFood(): Int? {
        val player = client.player ?: return null
        val foods = stacks()
            .filter { it.index < 36 }
            .mapNotNull { s ->
                s.value.get(DataComponents.FOOD)?.let { FoodPolicy.Food(s.index, s.value.itemId.path, it.nutrition()) }
            }
        return FoodPolicy.choose(foods, player.foodData.foodLevel, player.health, player.maxHealth)
    }

    fun hasGoldenApple(): Boolean = stacks().any { it.index < 36 && FoodPolicy.isPrecious(it.value.itemId.path) }

    suspend fun equipBestTool(block: Block): Boolean {
        val state = block.defaultBlockState()
        val best = onMainThread {
            bagStacks().filter { it.value.getDestroySpeed(state) > 1.0f }
                .maxByOrNull { it.value.getDestroySpeed(state) }?.value?.itemId
        } ?: return false
        return equip(best)
    }

    fun findBestWeaponSlot(): Int? = stacks()
        .filter { it.index < 36 }
        .map { it.index to Threats.weaponScore(it.value.itemId.path) }
        .filter { it.second > 0 }
        .maxByOrNull { it.second }?.first

    fun bestWeaponScore(): Int = stacks()
        .filter { it.index < 36 }
        .maxOfOrNull { Threats.weaponScore(it.value.itemId.path) } ?: 0

    // empty hotbar slot first, else least combat-relevant (right side so slot 0 stays for weapons)
    fun tempHotbarSlot(avoidSlot: Int = -1): Int {
        val inv = client.player?.inventory ?: return 8
        for (i in 8 downTo 0) {
            if (i != avoidSlot && inv.getItem(i).isEmpty) return i
        }
        return (8 downTo 0)
            .filter { it != avoidSlot }
            .minByOrNull { Threats.weaponScore(inv.getItem(it).itemId.path) } ?: 8
    }

    suspend fun equipBestWeapon(): Boolean {
        val slot = findBestWeaponSlot() ?: return false
        val player = client.player ?: return false
        if (player.inventory.selectedSlot == slot) return true
        return selectInHotbar(slot)
    }

    suspend fun eatOnce(abortIf: () -> Boolean = { false }): Boolean {
        val player = client.player ?: return false
        val slot = findFood() ?: return false
        val previous = onMainThread { player.inventory.selectedSlot }
        val beforeFood = onMainThread { player.foodData.foodLevel }
        val beforeHealth = onMainThread { player.health + player.absorptionAmount }
        val weaponSlot = findBestWeaponSlot() ?: -1
        val swapTarget = if (slot >= 9) tempHotbarSlot(avoidSlot = weaponSlot) else -1
        var swapped = false
        var aborted = false
        try {
            if (slot >= 9) {
                val ok = onMainThread {
                    val gm = client.gameMode ?: return@onMainThread false
                    closeOtherMenu()
                    gm.handleContainerInput(
                        player.inventoryMenu.containerId,
                        playerHandlerSlot(slot),
                        swapTarget,
                        ContainerInput.SWAP,
                        player
                    )
                    swapped = true
                    player.inventory.selectedSlot = swapTarget
                    true
                }
                if (!ok) return false
                delay(50)
            } else {
                selectInHotbar(slot)
            }
            if (onMainThread { player.mainHandItem.get(DataComponents.FOOD) == null }) return false
            onMainThread { client.options.keyUse.isDown = true }
            var startedUsing = false
            val finished = awaitUntil(2_500, 100) {
                onMainThread {
                    if (abortIf()) {
                        aborted = true
                        return@onMainThread true
                    }
                    if (player.isUsingItem) startedUsing = true
                    player.foodData.foodLevel > beforeFood ||
                        player.health + player.absorptionAmount > beforeHealth + 0.1f ||
                        (startedUsing && !player.isUsingItem)
                }
            }
            return finished && !aborted
        } finally {
            cleanup {
                onMainThread {
                    client.options.keyUse.isDown = false
                    if (swapped && player.containerMenu === player.inventoryMenu) {
                        client.gameMode?.handleContainerInput(
                            player.inventoryMenu.containerId,
                            playerHandlerSlot(slot),
                            swapTarget,
                            ContainerInput.SWAP,
                            player
                        )
                    }
                    player.inventory.selectedSlot = previous
                }
            }
        }
    }

    suspend fun eatUntilSafe(maxBites: Int = 3, stopIf: () -> Boolean = { false }): Int {
        val player = client.player ?: return 0
        var eaten = 0
        while (eaten < maxBites) {
            if (onMainThread { stopIf() }) break
            val needsMore = onMainThread {
                if (eaten == 0) true else FoodPolicy.needsMoreBites(player.foodData.foodLevel, player.health, player.maxHealth)
            }
            if (!needsMore) break
            if (!eatOnce(abortIf = stopIf)) break
            eaten++
        }
        return eaten
    }

    private val armorSlots = setOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

    suspend fun equip(itemId: Identifier, hotbarSlot: Int = -1): Boolean {
        val info = onMainThread {
            val player = client.player ?: return@onMainThread null
            val slot = findItem(itemId) ?: return@onMainThread null
            val wearSlot = player.inventory.getItem(slot).get(DataComponents.EQUIPPABLE)?.slot?.takeIf { it in armorSlots }
            val targetBar = if (hotbarSlot >= 0) hotbarSlot else tempHotbarSlot(avoidSlot = findBestWeaponSlot() ?: -1)
            Triple(slot, wearSlot, targetBar)
        } ?: return false
        val (slot, wearSlot, targetBar) = info
        return if (wearSlot != null) equipToEquipmentSlot(slot, wearSlot) else selectInHotbar(slot, targetBar)
    }

    suspend fun equipToSlot(itemId: Identifier, target: EquipmentSlot, requireInventoryMenu: Boolean = false): Boolean {
        val slot = onMainThread { findItem(itemId) } ?: return false
        return equipToEquipmentSlot(slot, target, requireInventoryMenu)
    }

    suspend fun equipToOffhand(itemId: Identifier, requireInventoryMenu: Boolean = false): Boolean =
        equipToSlot(itemId, EquipmentSlot.OFFHAND, requireInventoryMenu)

    suspend fun <T> withTemporaryItem(
        itemId: Identifier,
        requireInventoryMenu: Boolean = false,
        block: suspend () -> T,
    ): T? {
        val player = client.player ?: return null
        var previous = 0
        var slot = -1
        var swapTarget = -1
        var swapped = false
        var selected = false
        try {
            val ready = onMainThread {
                if (requireInventoryMenu && player.containerMenu !== player.inventoryMenu) return@onMainThread false
                val found = findItem(itemId) ?: return@onMainThread false
                slot = found
                previous = player.inventory.selectedSlot
                if (found >= 9) {
                    val gm = client.gameMode ?: return@onMainThread false
                    if (!requireInventoryMenu) closeOtherMenu()
                    val weaponSlot = findBestWeaponSlot() ?: -1
                    swapTarget = tempHotbarSlot(avoidSlot = weaponSlot)
                    gm.handleContainerInput(
                        player.inventoryMenu.containerId,
                        playerHandlerSlot(found),
                        swapTarget,
                        ContainerInput.SWAP,
                        player
                    )
                    swapped = true
                    player.inventory.selectedSlot = swapTarget
                } else {
                    player.inventory.selectedSlot = found
                }
                selected = true
                true
            }
            if (!ready) return null
            delay(50)
            if (onMainThread { player.mainHandItem.itemId != itemId }) return null
            return block()
        } finally {
            cleanup {
                onMainThread {
                    if (swapped && player.containerMenu === player.inventoryMenu) {
                        client.gameMode?.handleContainerInput(
                            player.inventoryMenu.containerId,
                            playerHandlerSlot(slot),
                            swapTarget,
                            ContainerInput.SWAP,
                            player
                        )
                    }
                    if (selected) player.inventory.selectedSlot = previous
                }
            }
        }
    }

    suspend fun selectInHotbar(slot: Int, hotbarSlot: Int = 0): Boolean {
        val player = client.player ?: return false
        onMainThread {
            if (slot < 9) {
                player.inventory.selectedSlot = slot
            } else {
                closeOtherMenu()
                client.gameMode?.handleContainerInput(
                    player.inventoryMenu.containerId, playerHandlerSlot(slot), hotbarSlot, ContainerInput.SWAP, player)
                player.inventory.selectedSlot = hotbarSlot
            }
        }
        delay(50)
        return true
    }

    // close any open container before sending inventoryMenu indices (main thread)
    private fun closeOtherMenu() {
        val player = client.player ?: return
        if (player.containerMenu !== player.inventoryMenu) player.closeContainer()
    }

    private suspend fun equipToEquipmentSlot(invSlot: Int, target: EquipmentSlot, requireInventoryMenu: Boolean = false): Boolean {
        val player = client.player ?: return false
        val handlerTarget = when (target) {
            EquipmentSlot.HEAD -> 5
            EquipmentSlot.CHEST -> 6
            EquipmentSlot.LEGS -> 7
            EquipmentSlot.FEET -> 8
            EquipmentSlot.OFFHAND -> 45
            else -> return selectInHotbar(invSlot)
        }
        val handlerSource = playerHandlerSlot(invSlot)
        val ok = onMainThread {
            val im = client.gameMode ?: return@onMainThread false
            if (requireInventoryMenu && player.containerMenu !== player.inventoryMenu) return@onMainThread false
            if (!requireInventoryMenu) closeOtherMenu()
            val handler = player.inventoryMenu
            im.handleContainerInput(handler.containerId, handlerSource, 0, ContainerInput.PICKUP, player)
            im.handleContainerInput(handler.containerId, handlerTarget, 0, ContainerInput.PICKUP, player)
            if (!handler.carried.isEmpty) im.handleContainerInput(handler.containerId, handlerSource, 0, ContainerInput.PICKUP, player)
            true
        }
        if (!ok) return false
        delay(100)
        return true
    }

    suspend fun drop(itemId: Identifier, count: Int): Int {
        val player = client.player ?: return 0
        var dropped = 0
        while (dropped < count) {
            val threw = onMainThread {
                val gm = client.gameMode ?: return@onMainThread false
                val index = findItem(itemId) ?: return@onMainThread false
                closeOtherMenu()
                gm.handleContainerInput(
                    player.inventoryMenu.containerId, playerHandlerSlot(index), 0, ContainerInput.THROW, player
                )
                true
            }
            if (!threw) break
            delay(50)
            dropped++
        }
        return dropped
    }
}
