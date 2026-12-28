// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NetherAndCombatVrSpecTest {
    @Test
    fun bowFiringAndArmorShieldMitigationBehaveDeterministically() {
        val loadout = BowAndArmorLoadout(
            hasBow = true,
            arrowCount = 8,
            armorPoints = 15,
            wearingGoldHelmet = true,
            shieldRaised = false,
        )
        assertTrue(loadout.canFireBow())
        assertEquals(8, loadout.arrowCount)
        assertEquals(15, loadout.armorPoints)
        assertTrue(loadout.wearingGoldHelmet)
        assertFalse(loadout.shieldRaised)
        assertEquals(4, loadout.effectiveDamage(10))
        assertEquals(0, loadout.effectiveDamage(0))
        assertEquals(0, loadout.effectiveDamage(-5))
        assertEquals(0, loadout.effectiveDamage(Int.MIN_VALUE))

        val blocking = loadout.copy(shieldRaised = true)
        assertFalse(blocking.canFireBow())
        assertEquals(0, blocking.effectiveDamage(10))

        assertFalse(loadout.copy(hasBow = false).canFireBow())
        assertFalse(loadout.copy(arrowCount = 0).canFireBow())

        assertEquals(10, loadout.copy(armorPoints = -4).effectiveDamage(10))
        assertEquals(2, loadout.copy(armorPoints = 25).effectiveDamage(10))
        assertEquals(1, loadout.copy(armorPoints = 20).effectiveDamage(1))
        assertEquals(429496729, loadout.copy(armorPoints = 20).effectiveDamage(Int.MAX_VALUE))

        assertEquals("#0F172A", SurvivalDimension.OVERWORLD.skyHexCaliberSafe)
        assertEquals(1.0f, SurvivalDimension.OVERWORLD.coordinateScaleToOverworld, 1e-6f)
        assertEquals("#162033", SurvivalDimension.NETHER.skyHexCaliberSafe)
        assertEquals(8.0f, SurvivalDimension.NETHER.coordinateScaleToOverworld, 1e-6f)

        val err = assertThrows(IllegalArgumentException::class.java) {
            loadout.copy(arrowCount = -1)
        }
        assertTrue(err.message!!.contains("non-negative"))
    }
}
