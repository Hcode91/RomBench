package com.rombench.core

import com.rombench.core.library.SlotFolders
import com.rombench.core.library.SlotFolders.Rename
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SlotFoldersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val tid = "0004000000055D00"

    @Test
    fun parsesActiveAndDisabledFolders() {
        val a = SlotFolders.parse(tid, mapOf(tid to "HD Pack"))!!
        assertTrue(a.active); assertEquals("HD Pack", a.name); assertEquals(tid, a.id)
        val d = SlotFolders.parse("$tid.Translation.disabled")!!
        assertFalse(d.active); assertEquals("Translation", d.name); assertEquals(tid, d.id)
        val plain = SlotFolders.parse("$tid.disabled")!!
        assertFalse(plain.active); assertEquals(tid, plain.id)
        assertNull(SlotFolders.parse(".hidden"))
        assertTrue(SlotFolders.isTitleId(tid)); assertFalse(SlotFolders.isTitleId("GALE01"))
    }

    @Test
    fun enablingSwapsOutTheCurrentActiveFolder() {
        val slots = listOf(
            SlotFolders.parse(tid, mapOf(tid to "Old"))!!,
            SlotFolders.parse("$tid.New.disabled")!!,
            SlotFolders.parse("$tid.Old.disabled")!!
        )
        val plan = SlotFolders.planEnable(slots, slots[1])
        assertEquals(listOf(Rename(tid, "$tid.Old_2.disabled"), Rename("$tid.New.disabled", tid)), plan)
        assertEquals(listOf(Rename(tid, "$tid.Old_2.disabled")), SlotFolders.planDisable(slots, slots[0]))
        assertTrue(SlotFolders.planEnable(slots, slots[0]).isEmpty())
    }

    @Test
    fun cleansNamesForFolders() {
        assertEquals("My_HD_Pack_v1_2", SlotFolders.cleanName(" My HD Pack (v1.2) "))
        assertEquals("Mod", SlotFolders.cleanName("   "))
        assertEquals("SLUS-20946", SlotFolders.cleanId(" SLUS-20946 "))
    }

    @Test
    fun findsModContentRootInsideWrappers() {
        val u = tmp.newFolder("u")
        File(u, "MyMod/$tid/romfs/a.bin").apply { parentFile.mkdirs(); writeText("x") }
        assertEquals(File(u, "MyMod/$tid"), SlotFolders.contentRoot(u, setOf("romfs", "exefs")))

        val t = tmp.newFolder("t")
        File(t, "GALE01/tex1.png").apply { parentFile.mkdirs(); writeText("x") }
        File(t, "GALE01/sub/tex2.png").apply { parentFile.mkdirs(); writeText("x") }
        assertEquals(File(t, "GALE01"), SlotFolders.contentRoot(t, emptySet()))
    }
}
