package org.mindcraftce.mindcraftUnleashed.neoforge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent
import net.neoforged.neoforge.client.gui.GuiLayer
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS

internal fun registerHudLayer(id: Identifier, render: (GuiGraphicsExtractor) -> Unit) {
    MOD_BUS.addListener(RegisterGuiLayersEvent::class.java) {
        it.registerAboveAll(id, GuiLayer { ctx, _ -> render(ctx) })
    }
}
