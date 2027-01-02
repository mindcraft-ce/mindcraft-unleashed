package org.mindcraftce.mindcraftUnleashed.fabric

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier

internal fun registerHudLayer(id: Identifier, render: (GuiGraphicsExtractor) -> Unit) {
    HudElementRegistry.addLast(id, HudElement { ctx, _ -> render(ctx) })
}
