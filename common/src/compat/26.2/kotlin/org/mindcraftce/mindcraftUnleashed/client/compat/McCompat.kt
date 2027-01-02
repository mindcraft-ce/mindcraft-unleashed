package org.mindcraftce.mindcraftUnleashed.client.compat

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.HolderLookup
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.levelgen.WorldDimensions
import net.minecraft.world.level.levelgen.presets.WorldPresets

fun Minecraft.currentScreen(): Screen? = gui.screen()

fun Minecraft.showScreen(screen: Screen?) = gui.setScreen(screen)

fun Minecraft.isHudHidden(): Boolean = gui.hud.isHidden

fun Minecraft.mainTarget(): RenderTarget = gameRenderer.mainRenderTarget()

val KEYBOARD_INPUT: InputConstants.Type = InputConstants.Type.KEYSYM

fun keyEvent(key: Int, modifiers: Int): KeyEvent = KeyEvent(key, 0, modifiers)

fun ClientPacketListener.rootCommandNames(): List<String> = commands.root.children.map { it.name }

// front then back
fun SignBlockEntity.sideTexts(): List<SignText> = listOf(getText(true), getText(false))

@Suppress("UNUSED_PARAMETER")
fun LocalPlayer.swingMainHand(attack: Boolean = false) = swing(InteractionHand.MAIN_HAND)

fun flatWorldDimensions(registries: HolderLookup.Provider): WorldDimensions =
    WorldPresets.createTestWorldDimensions(registries)
