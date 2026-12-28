// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniExperienceModalityTest {
    @Test
    fun modalitiesCoverAll15CoppaSafeArchetypes() {
        assertEquals(15, OmniVrModality.entries.size)
        OmniVrModality.entries.forEach { mod ->
            assertTrue(mod.coppaZeroCamMicCompliant)
            assertTrue(mod.id.isNotBlank())
            assertTrue(mod.projectionTag.isNotBlank())
        }
    }

    @Test
    fun top10OpenShowcaseEnforcesBennuAudioScrubAndCleanLicenses() {
        assertEquals(10, VerifiedTop10OpenShowcase.ITEMS.size)
        assertEquals((1..10).toList(), VerifiedTop10OpenShowcase.ITEMS.map { it.rank })
        val bennu = VerifiedTop10OpenShowcase.ITEMS[3]
        assertTrue(bennu.stripLicensedAudioOnIngest)
        VerifiedTop10OpenShowcase.ITEMS.forEach { item ->
            assertFalse(item.spdxLicense.contains("NC"))
        }
    }
}
