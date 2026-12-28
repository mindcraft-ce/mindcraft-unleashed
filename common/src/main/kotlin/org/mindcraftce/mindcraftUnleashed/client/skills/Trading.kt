package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MerchantMenu
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

private const val OFFERS_TIMEOUT_MS = 3_000L

class Trading(
    private val client: Minecraft,
    private val entityInteraction: EntityInteraction,
) {
    data class OfferInfo(
        val index: Int,
        val cost: String,
        val result: String,
        val uses: Int,
        val maxUses: Int,
        val disabled: Boolean,
    ) {
        fun describe(): String {
            val status = if (disabled) " [locked]" else ""
            return "$index: $cost -> $result ($uses/$maxUses used)$status"
        }
    }

    suspend fun listOffers(entity: Entity): List<OfferInfo>? {
        val handler = entityInteraction.interactAndAwait(entity) as? MerchantMenu ?: return null
        val player = client.player
        try {
            if (!awaitOffers(handler)) return emptyList()
            return onMainThread {
                handler.offers.mapIndexed { i, offer ->
                    val a = describe(offer.costA)
                    val b = offer.costB.takeIf { !it.isEmpty }?.let { " + " + describe(it) } ?: ""
                    OfferInfo(
                        index = i,
                        cost = a + b,
                        result = describe(offer.result),
                        uses = offer.uses,
                        maxUses = offer.maxUses,
                        disabled = offer.isOutOfStock,
                    )
                }
            }
        } finally {
            cleanup { onMainThread { if (player?.containerMenu === handler) player.closeContainer() } }
        }
    }

    suspend fun trade(entity: Entity, index: Int, count: Int): Pair<Int, String> {
        val handler = entityInteraction.interactAndAwait(entity) as? MerchantMenu
            ?: return 0 to "no merchant screen opened"
        val player = client.player ?: return 0 to "not connected"
        val syncId = handler.containerId

        try {
            if (!awaitOffers(handler)) return 0 to "the trader sent no offers"
            val initialCheck = onMainThread {
                when {
                    index < 0 || index >= handler.offers.size -> "trade index $index out of range (0..${handler.offers.size - 1})"
                    handler.offers[index].isOutOfStock -> "that trade is locked"
                    else -> null
                }
            }
            if (initialCheck != null) return 0 to initialCheck

            var traded = 0
            while (traded < count) {
                val state = onMainThread {
                    val offer = handler.offers.getOrNull(index) ?: return@onMainThread null
                    if (offer.isOutOfStock) return@onMainThread -1
                    val usesBefore = offer.uses
                    handler.setSelectionHint(index)
                    handler.tryMoveItems(index)
                    player.connection.send(ServerboundSelectTradePacket(index))
                    usesBefore
                }
                if (state == null) return traded to "trade offer disappeared"
                if (state < 0) return traded to if (traded == 0) "that trade is locked" else "trade locked after $traded"

                // output only fills if we could afford the inputs
                val affordable = awaitUntil(2000) { onMainThread { !handler.slots[2].item.isEmpty } }
                if (!affordable) {
                    return traded to if (traded == 0) "can't afford this trade" else "ran out of payment items"
                }

                // single PICKUP avoids QUICK_MOVE executing up to maxUses trades at once
                val picked = onMainThread {
                    val result = handler.slots[2].item
                    val dest = findDepositSlot(handler, result) ?: return@onMainThread false
                    client.gameMode?.handleContainerInput(syncId, 2, 0, ContainerInput.PICKUP, player)
                    client.gameMode?.handleContainerInput(syncId, dest, 0, ContainerInput.PICKUP, player)
                    if (!handler.carried.isEmpty) {
                        val fallback = findEmptyPlayerSlot(handler)
                        if (fallback != null) {
                            client.gameMode?.handleContainerInput(syncId, fallback, 0, ContainerInput.PICKUP, player)
                        }
                    }
                    true
                }
                if (!picked) return traded to "inventory full"

                val confirmed = awaitUntil(2000) {
                    onMainThread {
                        val offer = handler.offers.getOrNull(index)
                        (offer != null && offer.uses > state) || handler.slots[2].item.isEmpty
                    }
                }
                if (!confirmed) return traded to "trade did not register (server lag?)"
                val delta = onMainThread {
                    val offer = handler.offers.getOrNull(index)
                    if (offer != null && offer.uses > state) offer.uses - state else 1
                }
                traded += delta
                delay(50)
            }
            return traded to "ok"
        } finally {
            cleanup {
                onMainThread {
                    if (player.containerMenu === handler) {
                        if (!handler.carried.isEmpty) {
                            findEmptyPlayerSlot(handler)?.let { slot ->
                                client.gameMode?.handleContainerInput(syncId, slot, 0, ContainerInput.PICKUP, player)
                            }
                        }
                        player.closeContainer()
                    }
                }
            }
        }
    }

    private fun findDepositSlot(handler: MerchantMenu, stack: ItemStack): Int? {
        if (stack.isEmpty) return null
        for (i in 3 until handler.slots.size) {
            val s = handler.slots[i].item
            if (!s.isEmpty && ItemStack.isSameItemSameComponents(s, stack) && s.count + stack.count <= s.maxStackSize) {
                return i
            }
        }
        return findEmptyPlayerSlot(handler)
    }

    private fun findEmptyPlayerSlot(handler: MerchantMenu): Int? =
        (3 until handler.slots.size).firstOrNull { handler.slots[it].item.isEmpty }

    // offers come in a later packet after the screen opens
    private suspend fun awaitOffers(handler: MerchantMenu): Boolean =
        awaitUntil(OFFERS_TIMEOUT_MS, 50) { onMainThread { handler.offers.isNotEmpty() } }

    private fun describe(stack: ItemStack): String = "${stack.count}x ${stack.itemId.path}"
}
