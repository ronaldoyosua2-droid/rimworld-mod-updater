package com.ronald.rimmodupdater

import android.graphics.Bitmap
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ActiveShots {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private var n = 0
    private fun shot(name: String) {
        val b = inst.uiAutomation.takeScreenshot()
        val s = Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), 480, 480 * b.height / b.width, true)
        File(inst.targetContext.filesDir, "shot_%02d_$name.jpg".format(n++)).outputStream().use { s.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }
    private fun get(o: Any, f: String): Any? = o.javaClass.getDeclaredField(f).apply { isAccessible = true }.get(o)
    private fun call(o: Any, f: String) { o.javaClass.getDeclaredMethod(f).apply { isAccessible = true }.invoke(o) }

    @Test fun parse() {
        assertEquals(setOf("brrainz.harmony", "ludeon.rimworld", "a.b"), ActiveMods.parse(Game.RIMWORLD,
            "\uFEFF<?xml version=\"1.0\"?>\r\n<ModsConfigData>\r\n  <version>1.6</version>\r\n  <activeMods>\r\n    <li>brrainz.harmony_steam</li>\r\n    <li>Ludeon.RimWorld</li>\r\n <li>a.b</li>  </activeMods>\r\n  <knownExpansions>\r\n    <li>ludeon.rimworld.royalty</li>\r\n  </knownExpansions>\r\n</ModsConfigData>"))
        assertEquals(null, ActiveMods.parse(Game.RIMWORLD, "<Prefs/>"))
        assertEquals(setOf("tsarslib", "errormagnifier"), ActiveMods.parse(Game.ZOMBOID,
            "VERSION = 1,\r\n\r\nmods\r\n{\r\n    mod = \\tsarslib,\r\n    mod = ErrorMagnifier,\r\n}\r\n\r\nmaps\r\n{\r\n}\r\n"))
        assertEquals(emptySet<String>(), ActiveMods.parse(Game.ZOMBOID, "VERSION = 1,\nmods\n{\n}\nmaps\n{\n}\n"))
        assertEquals(setOf("dark ui", "p-music"), ActiveMods.parse(Game.KENSHI, "Dark UI.mod\r\nP-Music.mod\r\n\r\n"))
    }

    private fun texts(v: View, out: MutableList<android.widget.TextView> = mutableListOf()): List<android.widget.TextView> {
        if (v is android.widget.TextView && v.isShown) out += v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }
    private fun all() = android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap { texts(it) }
    private val day = 86400000L

    @Test fun installed() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        val rw = File(ctx.filesDir, "instances/RimWorld-1.7").apply { deleteRecursively(); mkdirs() }
        File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config").mkdirs()
        File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config/ModsConfig.xml").writeText("<ModsConfigData><activeMods><li>a.m0</li><li>a.m2</li></activeMods></ModsConfigData>")
        val now = System.currentTimeMillis()
        for (i in 0..5) { val m = File(rw, "Mods/m$i"); File(m, "About").mkdirs(); File(m, "Textures/deep/deeper").mkdirs()
            File(m, "About/About.xml").apply { writeText("<ModMetaData><name>Mod $i</name><packageId>a.m$i</packageId></ModMetaData>"); setLastModified(now - 3 * day) }
            File(m, "Textures/deep/deeper/x.png").apply { writeText("x"); setLastModified(now - (20 + i) * day) }
            File(m, "old.txt").apply { writeText("x"); setLastModified(315532800000L) } }
        fun tree(f: File) = android.provider.DocumentsContract.buildTreeDocumentUri("fake.rimdroid", f.path)
        val inst17 = tree(rw); val modsTree = tree(File(rw, "Mods"))
        assertEquals(setOf("a.m0", "a.m2"), ActiveMods.read(ctx, Game.RIMWORLD, inst17))
        assertEquals(setOf("a.m0", "a.m2"), ActiveMods.read(ctx, Game.RIMWORLD, tree(File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config"))))
        assertEquals(null, ActiveMods.read(ctx, Game.RIMWORLD, modsTree))
        val store = ModStore(ctx)
        store.setActiveTreeFor("rimworld", inst17.toString())
        store.save((0..4).map { ModEntry("382672310$it", "Mod $it", "folder", modsTree.toString(), "m$it", status = if (it == 1) "Update available!" else "Up to date", updateAvailable = it == 1,
            lastUpdated = when (it) { 1 -> now - day; 2 -> now - 30 * day; 3 -> now - 1000; else -> 0 }, lastUpdatedFiles = 25, installedAt = if (it == 3) now else 0) })
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(9000)
            sc.onActivity { a -> (get(a, "updateBanner") as View).visibility = View.GONE }
            Thread.sleep(500); shot("cards")
            val s = ModStore(ctx).load().associateBy { it.subPath }
            assertEquals((now - 20 * day) / 1000, s["m0"]!!.installedAt / 1000); assertEquals(true, s["m0"]!!.installedEst)
            assertEquals((now - 21 * day) / 1000, s["m1"]!!.installedAt / 1000)
            assertEquals((now - 30 * day), s["m2"]!!.installedAt) // never later than a recorded update
            assertEquals(now, s["m3"]!!.installedAt); assertEquals(false, s["m3"]!!.installedEst)
            // m5 was not in the list: found by the rescan, exact time
            assertEquals(false, s["m5"]!!.installedEst); assertEquals(true, s["m5"]!!.installedAt >= now)
            assertEquals(listOf(1, 0, 1, 0), listOf("m0", "m1", "m2", "m5").map { s[it]!!.active })
            ctx.getSharedPreferences("settings", 0).edit().putString("sortMode", "installed").commit()
            sc.onActivity { call(it, "doRenderList") }; Thread.sleep(900); shot("sorted")
            sc.onActivity { call(it, "showViewMenu") }; Thread.sleep(900); shot("menu")
            inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(1200)
            sc.onActivity { call(it, "askActiveFolder") }; Thread.sleep(900); shot("ask")
        }
    }

    @Test fun race() {
        inst.targetContext.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(6000)
            sc.onActivity { a -> a.javaClass.getDeclaredMethod("showInstallSearch", Boolean::class.java).apply { isAccessible = true }.invoke(a, false) }
            Thread.sleep(150) // popular list still loading
            inst.runOnMainSync {
                (all().first { it is android.widget.EditText && it.hint?.toString() == "Mod name…" } as android.widget.EditText).let { it.setText("harmony"); it.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) }
            }
            Thread.sleep(15000); shot("race")
            val t = all().map { it.text.toString() }
            assertEquals(t.filter { it.startsWith("> ") }.toString(), true, t.any { it.startsWith("> \"harmony\"") })
            assertEquals(false, t.any { it.startsWith("> popular") || it.startsWith("#1 ·") })
        }
    }
}
