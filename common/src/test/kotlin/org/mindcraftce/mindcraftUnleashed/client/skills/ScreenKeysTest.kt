package org.mindcraftce.mindcraftUnleashed.client.skills

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.input.InputQuirks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.compat.keyEvent

class ScreenKeysTest {
    @Test
    fun keyNames() {
        assertEquals(InputConstants.KEY_RETURN to 0, ScreenKeys.parse("Enter"))
        assertEquals((InputConstants.KEY_A + ('t' - 'a')) to ScreenKeys.MOD_CONTROL, ScreenKeys.parse("ctrl+t"))
        assertEquals(InputConstants.KEY_TAB to ScreenKeys.MOD_SHIFT, ScreenKeys.parse("shift + tab"))
        assertEquals(InputConstants.KEY_F1 to 0, ScreenKeys.parse("f1"))
        assertEquals((InputConstants.KEY_1 + 6) to 0, ScreenKeys.parse("7"))
        assertEquals(InputConstants.KEY_0 to 0, ScreenKeys.parse("0"))
        assertNull(ScreenKeys.parse("hyper"))
        assertNull(ScreenKeys.parse("meta+a"))
        assertEquals(
            listOf(InputConstants.KEY_LCONTROL, InputConstants.KEY_LSHIFT),
            ScreenKeys.modifierKeys(ScreenKeys.MOD_CONTROL or ScreenKeys.MOD_SHIFT)
        )
    }

    @Test
    fun keyEventMatchesMinecraftChecks() {
        val (escKey, escMods) = ScreenKeys.parse("escape")!!
        assertTrue(keyEvent(escKey, escMods).isEscape)

        val (enterKey, enterMods) = ScreenKeys.parse("enter")!!
        assertTrue(keyEvent(enterKey, enterMods).isConfirmation)

        val (copyKey, copyMods) = ScreenKeys.parse("ctrl+c")!!
        val copyEv = keyEvent(copyKey, copyMods)
        assertTrue(copyEv.hasControlDown())
        assertTrue(keyEvent(copyKey, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER).isCopy)
        if (!InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY) {
            assertTrue(copyEv.isCopy)
        }
    }
}
