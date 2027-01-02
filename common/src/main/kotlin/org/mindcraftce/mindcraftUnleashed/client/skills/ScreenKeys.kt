package org.mindcraftce.mindcraftUnleashed.client.skills

import com.mojang.blaze3d.platform.InputConstants

// key chords ("ctrl+t", "enter") to MC InputConstants key codes and modifier bits
object ScreenKeys {
    val MOD_SHIFT: Int get() = InputConstants.MOD_SHIFT
    val MOD_CONTROL: Int get() = InputConstants.MOD_CONTROL
    val MOD_ALT: Int get() = InputConstants.MOD_ALT

    fun parse(spec: String): Pair<Int, Int>? {
        val parts = spec.trim().lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var mods = 0
        for (m in parts.dropLast(1)) mods = mods or (MODS[m] ?: return null)
        val key = parts.last().let { KEYS[it] ?: single(it) } ?: return null
        return key to mods
    }

    fun modifierKeys(mods: Int): List<Int> = listOfNotNull(
        InputConstants.KEY_LCONTROL.takeIf { mods and MOD_CONTROL != 0 },
        InputConstants.KEY_LSHIFT.takeIf { mods and MOD_SHIFT != 0 },
        InputConstants.KEY_LALT.takeIf { mods and MOD_ALT != 0 },
    )

    private fun single(k: String): Int? = when {
        k.length == 1 && k[0] in 'a'..'z' -> InputConstants.KEY_A + (k[0] - 'a')
        k.length == 1 && k[0] == '0' -> InputConstants.KEY_0
        k.length == 1 && k[0] in '1'..'9' -> InputConstants.KEY_1 + (k[0] - '1')
        k.matches(Regex("f([1-9]|1[0-2])")) -> InputConstants.KEY_F1 + (k.drop(1).toInt() - 1)
        else -> null
    }

    private val MODS = mapOf(
        "ctrl" to InputConstants.MOD_CONTROL,
        "control" to InputConstants.MOD_CONTROL,
        "shift" to InputConstants.MOD_SHIFT,
        "alt" to InputConstants.MOD_ALT,
    )

    private val KEYS = mapOf(
        "enter" to InputConstants.KEY_RETURN, "return" to InputConstants.KEY_RETURN,
        "tab" to InputConstants.KEY_TAB, "backspace" to InputConstants.KEY_BACKSPACE,
        "insert" to InputConstants.KEY_INSERT, "delete" to InputConstants.KEY_DELETE,
        "right" to InputConstants.KEY_RIGHT, "left" to InputConstants.KEY_LEFT,
        "down" to InputConstants.KEY_DOWN, "up" to InputConstants.KEY_UP,
        "pageup" to InputConstants.KEY_PAGEUP, "pagedown" to InputConstants.KEY_PAGEDOWN,
        "home" to InputConstants.KEY_HOME, "end" to InputConstants.KEY_END,
        "space" to InputConstants.KEY_SPACE,
        "escape" to InputConstants.KEY_ESCAPE, "esc" to InputConstants.KEY_ESCAPE,
        "ctrl" to InputConstants.KEY_LCONTROL, "shift" to InputConstants.KEY_LSHIFT, "alt" to InputConstants.KEY_LALT,
    )
}
