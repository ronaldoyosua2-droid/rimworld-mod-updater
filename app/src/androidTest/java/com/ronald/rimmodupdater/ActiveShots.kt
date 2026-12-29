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

    @Test fun camera() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").putString("filterKind", "update").commit()
        val rw = File(ctx.filesDir, "instances/RimWorld-1.7").apply { deleteRecursively(); mkdirs() }
        val cfg = File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config").apply { mkdirs() }
        File(cfg, "ModsConfig.xml").writeText("<ModsConfigData><activeMods><li>brrainz.harmony</li><li>a.m3</li></activeMods></ModsConfigData>")
        val now = System.currentTimeMillis()
        fun mod(n: String, xml: String, age: Int, files: Int = 1) { val m = File(rw, "Mods/$n"); File(m, "About").mkdirs(); File(m, "About/About.xml").apply { writeText(xml); setLastModified(now - age * day) }
            for (k in 1..files) File(m, "t$k").apply { mkdirs() } }
        mod("cam", cam, 5); mod("har", "<ModMetaData><packageId>brrainz.harmony</packageId></ModMetaData>", 6)
        for (i in 1..150) mod("m$i", "<ModMetaData><packageId>a.m$i</packageId></ModMetaData>", i % 60 + 1, 25)
        fun tree(f: File) = android.provider.DocumentsContract.buildTreeDocumentUri("fake.rimdroid", f.path).toString()
        val store = ModStore(ctx)
        store.setActiveTreeFor("rimworld", tree(rw))
        // state left by build 71: Camera+ stored as harmony, shown active
        store.save(listOf(ModEntry("867467808", "Camera+", "folder", tree(File(rw, "Mods")), "cam", status = "Update available!", updateAvailable = true, packageId = "brrainz.harmony", active = 1),
            ModEntry("2009463077", "Harmony", "folder", tree(File(rw, "Mods")), "har", status = "Update available!", updateAvailable = true, packageId = "brrainz.harmony", active = 1)) +
            (1..150).map { ModEntry("29000%05d".format(it), "Mod $it", "folder", tree(File(rw, "Mods")), "m$it", status = "Up to date", packageId = "a.m$it") } +
            ModEntry("2900099999", "Gone", "folder", tree(File(rw, "Nope")), "zz", status = "Up to date"))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            var act: MainActivity? = null
            sc.onActivity { act = it }
            @Suppress("UNCHECKED_CAST") val live = get(act!!, "mods") as List<ModEntry>
            val t0 = android.os.SystemClock.uptimeMillis()
            for (k in 0..80) { Thread.sleep(700)
                val t = all().map { it.text.toString() }.filter { it.startsWith("installed") }
                val left = live.count { it.installedAt == 0L }
                File(ctx.filesDir, "trace.txt").appendText("${android.os.SystemClock.uptimeMillis() - t0}ms left=$left pkg=${live.count { it.packageId.isNotEmpty() }} estimating=${get(act!!, "estimating")} | ${t.joinToString(" | ") { it.lines().first() }}\n")
                if (k in 1..12 && k % 3 == 0) shot("checking")
                if (left <= 1) break }
            Thread.sleep(3000)
            sc.onActivity { a -> (get(a, "updateBanner") as View).visibility = View.GONE }; Thread.sleep(500); shot("done")
            val s = ModStore(ctx).load().associateBy { it.subPath }
            assertEquals("brrainz.cameraplus", s["cam"]!!.packageId); assertEquals(0, s["cam"]!!.active)
            assertEquals(1, s["har"]!!.active); assertEquals(1, s["m3"]!!.active); assertEquals(0, s["m4"]!!.active)
            assertEquals((now - 5 * day) / 1000, s["cam"]!!.installedAt / 1000)
            assertEquals(152, s.values.count { it.installedAt > 0 }); assertEquals(0L, s["zz"]!!.installedAt)
            sc.onActivity { assertEquals(0, all().count { it.text.contains("checking…") }) }
        }
    }
}
