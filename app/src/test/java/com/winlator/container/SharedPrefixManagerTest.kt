package com.winlator.container

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedPrefixManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun container(id: String): Container = Container(id).apply {
        rootDir = tmp.newFolder("xuser-$id")
        containerVariant = Container.BIONIC
        wineVersion = "proton-9.0-arm64ec"
        putExtra("appVersion", "1")
        putExtra("dxwrapper", id)
        File(rootDir, ".wine").mkdirs()
        File(rootDir, ".wine/user.reg").writeText(id)
        File(rootDir, ".wine/drive_c").mkdirs()
    }

    @Test
    fun sharesWritablePrefixAndKeepsOriginals() {
        val a = container("a")
        val b = container("b")
        assertTrue(SharedPrefixManager.canShare(a, b))
        SharedPrefixManager.share(a, b)
        assertTrue(SharedPrefixManager.isLinked(a))
        assertTrue(SharedPrefixManager.isLinked(b))
        val aWine = File(a.rootDir, ".wine")
        val bWine = File(b.rootDir, ".wine")
        assertTrue(Files.isSameFile(aWine.toPath(), bWine.toPath()))
        File(bWine, "user.reg").writeText("shared change")
        assertEquals("shared change", File(aWine, "user.reg").readText())
        SharedPrefixManager.beginLaunch(b)
        assertEquals("a", b.getExtra("dxwrapper"))
        assertFalse(SharedPrefixManager.allowsConfig(b, "different", b.containerVariant))
        SharedPrefixManager.restore(b)
        assertFalse(SharedPrefixManager.isLinked(b))
        assertEquals("b", File(bWine, "user.reg").readText())
        assertEquals("b", b.getExtra("dxwrapper"))
        assertEquals("shared change", File(aWine, "user.reg").readText())
        SharedPrefixManager.restore(a)
        assertEquals("a", File(aWine, "user.reg").readText())
    }

    @Test
    fun rejectsIncompatibleWineWithoutChangingFiles() {
        val a = container("a")
        val b = container("b")
        b.wineVersion = "other"
        assertFalse(SharedPrefixManager.canShare(a, b))
        assertFalse(SharedPrefixManager.isLinked(a))
        assertFalse(SharedPrefixManager.isLinked(b))
        assertEquals("b", File(b.rootDir, ".wine/user.reg").readText())
    }
}
