/*
 * EUC SoH Kotlin - State of Health analysis for Electric Unicycles
 * Copyright (C) 2026  Gauthier LE BARTZ LYAN
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.eucsoh.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Entry layout, and what a container name is allowed to be. */
class ArchiveEntryNamesTest {

    @Test
    fun `report and stats names follow the shared layout`() {
        assertEquals(
            "soh-Foot-AA:BB:CC:DD:EE:FF.pdf",
            ArchiveEntryNames.reportPdf("Foot", "AA:BB:CC:DD:EE:FF")
        )
        assertEquals(
            "soh_stats-Foot-AA:BB:CC:DD:EE:FF.csv",
            ArchiveEntryNames.statsCsv("Foot", "AA:BB:CC:DD:EE:FF")
        )
    }

    @Test
    fun `each source gets its own folder`() {
        val mac = "AA:BB:CC:DD:EE:FF"
        assertEquals("EUC World/run.csv", ArchiveEntryNames.sourceCsv("euc_world", mac, "run.csv"))
        assertEquals(
            "TuxWheel/AA_BB_CC_DD_EE_FF/run.csv",
            ArchiveEntryNames.sourceCsv("tuxwheel", mac, "run.csv")
        )
        assertEquals(
            "WheelLog/AA_BB_CC_DD_EE_FF/run.csv",
            ArchiveEntryNames.sourceCsv("wheellog", mac, "run.csv")
        )
    }

    @Test
    fun `an unknown source is kept in Other rather than dropped`() {
        assertEquals("Other/run.csv", ArchiveEntryNames.sourceCsv("something_new", "AA:BB", "run.csv"))
        assertEquals("Other/run.csv", ArchiveEntryNames.sourceCsv(null, "AA:BB", "run.csv"))
    }

    @Test
    fun `manifest entry name is the one both apps write`() {
        assertEquals("manifest.json", ArchiveEntryNames.MANIFEST)
    }

    @Test
    fun `plain relative names are safe`() {
        assertTrue(ArchiveEntryNames.isSafe("soh-Foot.pdf"))
        assertTrue(ArchiveEntryNames.isSafe("EUC World/2026_02_08.csv"))
        assertTrue(ArchiveEntryNames.isSafe("TuxWheel/AA_BB_CC_DD_EE_FF/café run.csv"))
        assertTrue(ArchiveEntryNames.isSafe("a/b/c/d.txt"))
    }

    @Test
    fun `path traversal is refused`() {
        assertFalse(ArchiveEntryNames.isSafe("../escape.txt"))
        assertFalse(ArchiveEntryNames.isSafe("a/../../escape.txt"))
        assertFalse(ArchiveEntryNames.isSafe(".."))
        assertFalse(ArchiveEntryNames.isSafe("a/../b"))
    }

    @Test
    fun `absolute and drive-prefixed names are refused`() {
        assertFalse(ArchiveEntryNames.isSafe("/etc/passwd"))
        assertFalse(ArchiveEntryNames.isSafe("\\windows\\system32"))
        assertFalse(ArchiveEntryNames.isSafe("C:\\Windows\\x.txt"))
    }

    @Test
    fun `empty and control characters are refused`() {
        assertFalse(ArchiveEntryNames.isSafe(""))
        assertFalse(ArchiveEntryNames.isSafe("a\u0000b"))
        assertFalse(ArchiveEntryNames.isSafe("a\u0001b"))
    }
}
