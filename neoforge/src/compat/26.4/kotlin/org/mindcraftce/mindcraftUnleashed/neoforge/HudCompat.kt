package org.mindcraftce.mindcraftUnleashed.neoforge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent
import net.neoforged.neoforge.client.gui.HudLayer
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS

internal fun registerHudLayer(id: Identifier, render: (GuiGraphicsExtractor) -> Unit) {
    MOD_BUS.addListener(RegisterHudLayersEvent::class.java) {
        it.registerAboveAll(id, HudLayer { ctx -> render(ctx) })
    }
}
