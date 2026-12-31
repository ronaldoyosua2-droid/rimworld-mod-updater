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

    @Test fun copy() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        val rw = File(ctx.filesDir, "instances/RimWorld-1.7").apply { deleteRecursively(); mkdirs() }
        val cfg = File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config").apply { mkdirs() }
        File(cfg, "ModsConfig.xml").writeText("<ModsConfigData><activeMods><li>zed.har</li><li>ludeon.rimworld</li><li>a.hud_steam</li><li>a.local</li></activeMods></ModsConfigData>")
        listOf("har" to "zed.har", "hud" to "a.hud", "loc" to "a.local", "cam" to "brrainz.cameraplus").forEach { (d, p) ->
            File(rw, "Mods/$d/About").mkdirs(); File(rw, "Mods/$d/About/About.xml").writeText("<ModMetaData><packageId>$p</packageId></ModMetaData>") }
        fun tree(f: File) = android.provider.DocumentsContract.buildTreeDocumentUri("fake.rimdroid", f.path).toString()
        val t = tree(File(rw, "Mods")); val store = ModStore(ctx)
        store.setActiveTreeFor("rimworld", tree(rw))
        store.save(listOf(ModEntry("867467808", "Camera+", "folder", t, "cam", status = "Up to date"), ModEntry("", "Local mod", "folder", t, "loc", status = "Up to date"),
            ModEntry("111111111", "A HUD", "folder", t, "hud", status = "Up to date"), ModEntry("2009463077", "Harmony", "folder", t, "har", status = "Up to date")))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(8000)
            sc.onActivity { a -> (get(a, "updateBanner") as View).visibility = View.GONE }; Thread.sleep(800); shot("copyline")
            val p = FloatArray(4)
            sc.onActivity { a -> val v = get(a, "summaryText") as android.widget.TextView; val l = IntArray(2); v.getLocationOnScreen(l)
                val ln = v.layout.getLineForOffset(v.text.indexOf("⧉")); val y = l[1] + (v.layout.getLineTop(ln) + v.layout.getLineBottom(ln)) / 2f
                p[0] = l[0] + v.layout.getPrimaryHorizontal(v.text.indexOf("⧉")) + 10; p[1] = y; p[2] = l[1] + 4f }
            tapAt(p[0], p[2]) // last_scan line: nothing may open
            assertEquals(false, all().any { it.text.contains("copy --active") })
            tapAt(p[0], p[1]); shot("copydlg")
            tapText("Copy (3)"); shot("copied")
            assertEquals("RimWorld - 3 active mods\n1. Harmony\n2. A HUD\n3. Local mod", clip(sc))
            tapAt(p[0], p[1]); tapText("Names + Workshop"); shot("links"); tapText("Copy (3)")
            assertEquals("RimWorld - 3 active mods\n1. Harmony - https://steamcommunity.com/sharedfiles/filedetails/?id=2009463077\n2. A HUD - https://steamcommunity.com/sharedfiles/filedetails/?id=111111111\n3. Local mod", clip(sc))
        }
    }
}
