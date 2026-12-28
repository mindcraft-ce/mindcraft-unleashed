package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.world.idString

object UseItemTool : Tool {
    override val name = "useItem"
    override val description = "Use (right-click) an item in the air: a bow, fishing rod, potion or food, or a mod's item that " +
        "opens a screen or acts when used (a portable terminal, a wand). Says what happened: the screen it opened (closed " +
        "again unless keepOpen), the item used up"
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to use (will equip it first)", required = false),
        ToolParameter("keepOpen", "boolean", "Leave a screen it opens open, for the next call to work in (default false)", required = false),
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val itemName = args.stringArg("item")
        if (itemName != null) {
            val itemId = Identifier.parse(itemName)
            if (!agent.inventoryOps.equip(itemId)) {
                return "No '$itemName' in inventory"
            }
        }

        val client = agent.client
        val player = client.player ?: return "Not connected"
        val (heldCount, isFood, usedItemName, screenBefore) = onMainThread {
            val heldStack = player.mainHandItem
            Quad(
                heldStack.count,
                heldStack.get(DataComponents.FOOD) != null,
                itemName ?: heldStack.hoverName.string,
                client.currentScreen()
            )
        }

        try {
            onMainThread { client.options.keyUse.isDown = true }
            val start = System.currentTimeMillis()
            if (isFood) {
                // eating takes ~1.6s
                var startedUsing = false
                while (System.currentTimeMillis() - start < 4000) {
                    delay(100)
                    val done = onMainThread {
                        if (player.isUsingItem) startedUsing = true
                        val current = player.mainHandItem
                        current.isEmpty || current.count < heldCount ||
                            (startedUsing && !player.isUsingItem) ||
                            (!startedUsing && System.currentTimeMillis() - start > 500)
                    }
                    if (done) break
                }
            } else {
                // hold a bit for bows/casting, stop early if a screen opens
                while (System.currentTimeMillis() - start < 1000) {
                    delay(50)
                    if (onMainThread { client.currentScreen().let { it != null && it !== screenBefore } }) break
                }
            }
        } finally {
            cleanup { onMainThread { client.options.keyUse.isDown = false } }
        }

        delay(150)
        val keepOpen = args.boolArg("keepOpen")
        val opened = onMainThread {
            val screen = client.currentScreen()?.takeIf { it !== screenBefore } ?: return@onMainThread null
            val menu = player.containerMenu.takeIf { it !== player.inventoryMenu }
            val what = menu?.let { m -> agent.menuOps.menuType(m)?.let { "menu ${idString(it)}" } ?: "menu ${m.javaClass.simpleName}" }
                ?: "screen ${screen.javaClass.simpleName}"
            if (!keepOpen) {
                if (menu != null) player.closeContainer() else client.showScreen(null)
            }
            what
        }
        val usedUp = onMainThread { player.mainHandItem.let { it.isEmpty || it.count < heldCount } }
        return "Used $usedItemName" + listOfNotNull(
            opened?.let { "it opened $it" + if (keepOpen) " (left open)" else " (closed again; keepOpen=true leaves it open)" },
            "it was used up".takeIf { usedUp && !isFood },
        ).joinToString("; ", prefix = ": ").takeIf { it.length > 2 }.orEmpty()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
