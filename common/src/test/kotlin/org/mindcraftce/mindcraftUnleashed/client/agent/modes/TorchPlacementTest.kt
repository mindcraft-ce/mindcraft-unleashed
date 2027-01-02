package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TorchPlacementTest {
    @Test
    fun triggersOnlyWhenDarkAirWithSupportAndNotNavigating() {
        assertTrue(
            TorchPlacement.canPlaceTorch(
                lightLevel = 6,
                posIsAir = true,
                hasFloorOrWallSupport = true,
                hasTorch = true,
                inventoryMenuOpen = true,
                navigationControlling = false,
            )
        )
        assertFalse(TorchPlacement.canPlaceTorch(7, true, true, true, true, false))
        assertFalse(TorchPlacement.canPlaceTorch(4, false, true, true, true, false))
        assertFalse(TorchPlacement.canPlaceTorch(4, true, false, true, true, false))
        assertFalse(TorchPlacement.canPlaceTorch(4, true, true, false, true, false))
        assertFalse(TorchPlacement.canPlaceTorch(4, true, true, true, false, false))
        assertFalse(TorchPlacement.canPlaceTorch(4, true, true, true, true, true))
    }

    @Test
    fun torchPlaceModeIsExclusiveSoItDoesNotOverlapCombatOrEating() {
        assertTrue(TorchPlaceMode().exclusive)
    }
}
