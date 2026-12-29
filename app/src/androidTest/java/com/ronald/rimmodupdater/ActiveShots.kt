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

    @Test fun screen() {
        inst.targetContext.getSharedPreferences("settings", 0).edit().putString("lang", "en").commit()
        val names = listOf("RimHUD", "Dubs Bad Hygiene", "Allow Tool", "Wall Light", "IsoRim Compatibility - [sbz] Fridge")
        val mods = (1..20).map { ModEntry("38267231%02d".format(it), names[it % 5] + " $it", "folder", "content://x/tree/y", "m$it",
            status = if (it % 4 == 1) "Update available!" else "Up to date", updateAvailable = it % 4 == 1) }
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(6000)
            fun act(b: (MainActivity) -> Unit) { sc.onActivity(b); Thread.sleep(900) }
            act { a ->
                (get(a, "updateBanner") as View).visibility = View.GONE
                @Suppress("UNCHECKED_CAST") (get(a, "mods") as MutableList<ModEntry>).addAll(mods); call(a, "doRenderList")
            }
            shot("unknown")
            act { call(it, "askActiveFolder") }; shot("ask")
            inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(1200)
            act { a -> mods.forEachIndexed { i, m -> m.active = if (i % 3 == 2) 0 else 1 }; call(a, "doRenderList") }
            shot("active")
            act { call(it, "showViewMenu") }; shot("menu")
            inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(1200)
            act { a -> inst.targetContext.getSharedPreferences("settings", 0).edit().putString("filterKind", "off").putString("sortMode", "active").commit(); call(a, "doRenderList") }
            shot("off")
            act { call(it, "updateActive") }; shot("update")
        }
    }

    private fun texts(v: View, out: MutableList<android.widget.TextView> = mutableListOf()): List<android.widget.TextView> {
        if (v is android.widget.TextView && v.isShown) out += v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    @Test fun subscribed() {
        inst.targetContext.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(6000)
            lateinit var act: MainActivity
            sc.onActivity { act = it }
            fun open(sub: Boolean) { sc.onActivity { a -> a.javaClass.getDeclaredMethod("showInstallSearch", Boolean::class.java).apply { isAccessible = true }.invoke(a, sub) } }
            open(true); Thread.sleep(2500); shot("login")
            inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(1500)
            val t = listOf("RimHUD", "Vanilla Furniture Expanded", "Harmony", "Vanilla Weapons Expanded", "Allow Tool", "Wall Light")
            sc.onActivity { a ->
                @Suppress("UNCHECKED_CAST") (get(a, "subsCache") as HashMap<String, List<WorkshopApi.Details>>)["rimworld"] = (1..60).map {
                    WorkshopApi.Details(id = "29000000%02d".format(it), ok = it != 7, title = t[it % 6] + " $it", timeUpdated = 1798000000L - it * 90000, fileSize = 1_500_000L * it, appId = 294100, contentId = "5") }
                @Suppress("UNCHECKED_CAST") (get(a, "mods") as MutableList<ModEntry>).addAll((15..60).map { ModEntry("29000000%02d".format(it), "x$it", "folder", "content://x/tree/y", "x$it") })
            }
            open(true); Thread.sleep(1800); shot("subs")
            // cari: ketik di kotak
            val root = android.view.inspector.WindowInspector.getGlobalWindowViews()
            inst.runOnMainSync { (root.flatMap { texts(it) }.first { it is android.widget.EditText && it.hint?.contains("ubscri") == true }).text.let { } ; (root.flatMap { texts(it) }.first { it is android.widget.EditText && it.hint?.contains("ubscri") == true } as android.widget.EditText).setText("vanilla") }
            Thread.sleep(1200); shot("subsearch")
            inst.runOnMainSync { root.flatMap { texts(it) }.first { it.text.startsWith("INSTALL TH") }.performClick() }
            Thread.sleep(1200); shot("subsconfirm")
            inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(1200)
            inst.runOnMainSync { root.flatMap { texts(it) }.first { it.text.toString() == "SEARCH" }.performClick() }
            Thread.sleep(6000); shot("searchtab")
            inst.runOnMainSync { root.flatMap { texts(it) }.first { it is android.widget.EditText && it.hint?.toString() == "Mod name…" }.let { (it as android.widget.EditText).setText("harmony") }
                root.flatMap { texts(it) }.last { it.text.toString() == "SEARCH" }.performClick() }
            Thread.sleep(6000); shot("searched")
            inst.runOnMainSync { root.flatMap { texts(it) }.first { it.text.toString() == "★ SUBSCRIBED" }.performClick() }
            Thread.sleep(1000); shot("back")
        }
    }
}
