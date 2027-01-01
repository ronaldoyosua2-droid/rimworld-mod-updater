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

    private val cam = "\uFEFF<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ModMetaData>\n  <name>Camera+</name>\n  <supportedVersions>\n    <li>1.7</li>\n  </supportedVersions>\n  <modDependencies>\n    <li>\n      <packageId>brrainz.harmony</packageId>\n      <displayName>Harmony</displayName>\n    </li>\n  </modDependencies>\n  <packageId>brrainz.cameraplus</packageId>\n <description>a</description></ModMetaData>"

    @Test fun pkg() {
        assertEquals("brrainz.cameraplus", ModReplace.packageIdIn(cam))
        assertEquals("a.b", ModReplace.packageIdIn("<ModMetaData><packageId>A.B</packageId><modDependencies><li><packageId>x.y</packageId></li></modDependencies></ModMetaData>"))
        assertEquals("a.b", ModReplace.packageIdIn("<ModMetaData><!-- <packageId>old.id</packageId> --><url /><modDependenciesByVersion><v1.6><li><packageId>x.y</packageId></li></v1.6></modDependenciesByVersion><li Class=\"x\"/><packageId> a.b </packageId></ModMetaData>"))
        assertEquals("a.b", ModReplace.packageIdIn("<ModMetaData><description><![CDATA[<b><packageId>q.q</packageId>]]></description>size <3 & x\n<packageId>a.b</packageId></ModMetaData>"))
        assertEquals("a.b", ModReplace.packageIdIn("<ModMetaData><description>hi</b><i>x</description><packageId>a.b</packageId></ModMetaData>"))
        assertEquals(null, ModReplace.packageIdIn("<ModMetaData><modDependencies><li><packageId>x.y</packageId></li></modDependencies></ModMetaData>"))
    }

    private fun tapAt(x: Float, y: Float) { inst.uiAutomation.executeShellCommand("input tap ${x.toInt()} ${y.toInt()}").close(); Thread.sleep(2500) }
    private fun tapText(t: String) { var p = FloatArray(2)
        inst.runOnMainSync { val v = all().last { it.text.toString().contains(t, true) }; val l = IntArray(2); v.getLocationOnScreen(l); p = floatArrayOf(l[0] + v.width / 2f, l[1] + v.height / 2f) }
        tapAt(p[0], p[1]) }
    private fun clip(sc: ActivityScenario<MainActivity>): String { var c = ""; sc.onActivity { c = it.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() ?: "" }; return c }

    private fun invoke(a: Any, n: String, vararg x: Any?) { a.javaClass.declaredMethods.first { it.name == n && it.parameterCount == x.size }.apply { isAccessible = true }.invoke(a, *x) }
    private fun idle(sc: ActivityScenario<MainActivity>) { var n = 0; do { Thread.sleep(1000); var b = true; sc.onActivity { b = get(it, "busy") as Boolean } } while (b && n++ < 50); Thread.sleep(2500) }
    private fun summary(sc: ActivityScenario<MainActivity>): String { var t = ""; sc.onActivity { t = (get(it, "summaryText") as android.widget.TextView).text.toString() + "\n" + (get(it, "instanceLabel") as android.widget.TextView).text }; return t }

    @Test fun total() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        ctx.getSharedPreferences("mods", 0).edit().clear().commit()
        val g = { m: String -> File(ctx.filesDir, "trace.txt").appendText(m + "\n") }
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(8000)
            lateinit var p: ProgressPanel
            sc.onActivity { a -> (get(a, "updateBanner") as View).visibility = View.GONE; p = get(a, "panel") as ProgressPanel }
            fun t(n: String) = (get(p, n) as android.widget.TextView).text.toString()
            fun sv() = get(p, "scroll") as android.widget.ScrollView
            p.start("UPDATE · 73 MODS", "Connecting to Steam…", "LOGIN")
            p.items("Updating 73 mods", (1..73).map { "Mod number $it" + (if (it % 9 == 0) " with a very long name that does not fit on the line" else "") to if (it == 5) 0L else it * 1048576L })
            fun run(i: Int) { p.begin(i); p.title("Mod number ${i + 1}"); p.caption("UPDATE · ${i + 1} OF 73"); p.badge("DOWNLOAD") }
            for (i in 0..9) { run(i); p.fraction(1f); p.end(i, i != 3) }
            run(10); Thread.sleep(2500)
            g("fresh ${t("pctView")} ${t("totalPct")} ${t("totalText")} | ${t("captionView")} | ${t("listView")} | ${JobState.title} / ${JobState.text.lines().first()}")
            assertEquals("0%", t("pctView"))
            p.fraction(1f); Thread.sleep(300); p.copying(); p.fraction(0f); p.fraction(0.5f)
            p.stats("1/2" to "files copied", "145 KB/s" to "speed", "~3 s" to "left", "2 s" to "elapsed"); p.detail("Copying…")
            repeat(5) { p.log("FILE", "Common/Assemblies/File$it.dll", "✓") }
            Thread.sleep(2500); shot("batch")
            g("copy ${t("pctView")} ${t("totalPct")} ${t("totalText")}")
            val r = android.graphics.Rect(); var vis = false; var bottom = 0
            inst.runOnMainSync { val log = all().last { it.text.toString() == "LOG" && it.isShown }; vis = log.getGlobalVisibleRect(r) && r.height() == log.height; val l = IntArray(2); p.island.getLocationOnScreen(l); bottom = l[1] + p.island.height }
            val h = ctx.resources.displayMetrics.heightPixels
            g("log visible=$vis bottom=$bottom screen=$h scrollY=${sv().scrollY}")
            assertEquals(true, vis); assertEquals(true, bottom < h)
            // real swipe on the list
            val y0 = sv().scrollY; val l = IntArray(2); inst.runOnMainSync { sv().getLocationOnScreen(l) }
            val x = l[0] + sv().width / 2; val a = l[1] + sv().height * 4 / 5; val b = l[1] + sv().height / 5
            inst.uiAutomation.executeShellCommand("input swipe $x $a $x $b 300").close(); Thread.sleep(1500)
            val y1 = sv().scrollY; shot("swiped"); assertEquals(true, y1 > y0 + 50)
            p.end(10, true); run(11); Thread.sleep(1000); val y2 = sv().scrollY
            g("scroll $y0 $y1 $y2"); assertEquals(y1, y2) // does not jump back while being scrolled
            Thread.sleep(5000); p.fraction(0.2f); Thread.sleep(1500); g("follow ${sv().scrollY}"); assertEquals(true, sv().scrollY < y1)
            inst.runOnMainSync { p.island.toggle() }; Thread.sleep(1800); shot("small"); inst.runOnMainSync { p.island.toggle() }
            p.end(11, true); for (i in 12..72) { run(i); p.fraction(1f); p.end(i, true) }
            p.caption("UPDATE · DONE"); p.title("72 of 73 succeeded"); p.badge("DONE"); p.fraction(1f); p.detail(""); p.finish(); Thread.sleep(2500); shot("done")
            g("done ${t("totalPct")} ${t("totalText")} | ${t("listView")} | ${JobState.title}"); assertEquals("100%", t("totalPct"))
            // one mod: as before
            p.start("UPDATE · 1 MODS", "x", "LOGIN"); p.items("Updating 1 mods", listOf("Harmony" to 2000000L)); p.begin(0); p.caption("UPDATE · 1 OF 1"); p.title("Harmony"); p.badge("DOWNLOAD"); p.fraction(0.4f); Thread.sleep(2500); shot("single")
            assertEquals(false, (get(p, "totalBox") as View).isShown); assertEquals(false, sv().isShown)
        }
    }
}
