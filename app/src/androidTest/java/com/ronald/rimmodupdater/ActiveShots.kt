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

    @Test fun instances() {
        val ctx = inst.targetContext
        ctx.getSharedPreferences("settings", 0).edit().clear().putString("lang", "en").commit()
        ctx.getSharedPreferences("mods", 0).edit().clear().commit()
        ctx.getSharedPreferences("local_mods", 0).edit().clear().commit()
        fun build(base: String, active: String, mods: List<Pair<String, String>>): File {
            val rw = File(ctx.filesDir, "$base/instances/RimWorld-1.7").apply { deleteRecursively(); mkdirs() }
            File(rw, "unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config").apply { mkdirs() }.let { File(it, "ModsConfig.xml").writeText("<ModsConfigData><activeMods>$active</activeMods></ModsConfigData>") }
            mods.forEach { (d, p) -> File(rw, "Mods/$d/About").mkdirs(); File(rw, "Mods/$d/About/About.xml").writeText("<ModMetaData><name>$d</name><packageId>$p</packageId></ModMetaData>") }
            return rw
        }
        val ori = build("ori", "<li>brrainz.harmony</li><li>me.guard</li>", listOf("Harmony_2009463077" to "brrainz.harmony", "Camera_867467808" to "brrainz.cameraplus", "Guard" to "me.guard"))
        val clo = build("clone", "<li>brrainz.cameraplus</li><li>me.fix</li>", listOf("Camera_867467808" to "brrainz.cameraplus", "Fix" to "me.fix"))
        File(clo, "Mods/Camera_867467808/About/PublishedFileId.txt").writeText("867467808")
        fun tree(a: String, f: File) = android.provider.DocumentsContract.buildTreeDocumentUri(a, f.path)
        val oriMods = tree("fake.rimdroid", File(ori, "Mods")).toString(); val cloMods = tree("fake.clone", File(clo, "Mods")).toString()
        val zips = File(ctx.filesDir, "zips").apply { mkdirs() }
        LocalMods.setTree(ctx, tree("fake.rimdroid", zips).toString())
        LocalMods.save(ctx, listOf(LocalMods.Record("me.guard", "Guard", "1", "Guard", 1), LocalMods.Record("me.fix", "Fix", "1", "Fix", 1)))
        // state of build 73: list from the original, output_dir pointing to the clone
        val store = ModStore(ctx)
        store.save(listOf(ModEntry("2009463077", "Harmony", "folder", oriMods, "Harmony_2009463077", status = "Up to date", lastUpdated = 1767000000000),
            ModEntry("867467808", "Camera+", "folder", oriMods, "Camera_867467808", status = "Up to date"), ModEntry("1", "Kenshi mod", "folder", oriMods, "k", game = "kenshi")))
        store.setActiveTreeFor("rimworld", tree("fake.rimdroid", ori).toString()); store.setOutputFor("rimworld", cloMods)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(8000); idle(sc)
            sc.onActivity { a -> (get(a, "updateBanner") as View).visibility = View.GONE }
            var t = summary(sc); File(ctx.filesDir, "trace.txt").appendText(t + "\n--\n"); shot("orig")
            assertEquals(t, true, t.contains("2 of 3 mods · 1 off · 1 local"))
            assertEquals(listOf("1", "2"), ModStore(ctx).instances().map { it.id }); assertEquals("1", ModStore(ctx).instanceId)
            sc.onActivity { invoke(it, "showInstances") }; Thread.sleep(1200); shot("pick"); inst.uiAutomation.executeShellCommand("input keyevent 4").close(); Thread.sleep(1200)
            // pick the clone's instance folder, as the folder picker would return it
            sc.onActivity { a -> invoke(a, "addInstance", tree("fake.clone", clo), null) }
            idle(sc); t = summary(sc); File(ctx.filesDir, "trace.txt").appendText(t + "\n--\n"); shot("clone")
            assertEquals(2, ModStore(ctx).instances().size); assertEquals("2", ModStore(ctx).instanceId)
            assertEquals(t, true, t.contains("2 of 2 mods · 0 off · 1 local"))
            val l = ModStore(ctx).load()
            assertEquals(listOf("867467808"), l.filter { it.game == "rimworld" }.map { it.workshopId }); assertEquals(1, l.count { it.game == "kenshi" })
            assertEquals(true, l.first { it.game == "rimworld" }.sourceUri!!.startsWith("content://fake.clone"))
            // install a local mod: must land in the clone only
            val src = File(ctx.cacheDir, "New").apply { File(this, "About").mkdirs() }; File(src, "About/About.xml").writeText("<ModMetaData><name>New</name><packageId>me.new</packageId></ModMetaData>")
            sc.onActivity { a -> invoke(a, "runLocalInstall", listOf(LocalMods.Found(src, "me.new", "New", "1")), false) }
            Thread.sleep(5000); shot("local")
            assertEquals(true, File(clo, "Mods/New/About/About.xml").exists()); assertEquals(false, File(ori, "Mods/New").exists())
            assertEquals(true, File(ori, "Mods/Guard").exists())
            inst.uiAutomation.executeShellCommand("input keyevent 4").close(); Thread.sleep(1500)
            sc.onActivity { invoke(it, "copyActive") }; Thread.sleep(2500); tapText("Copy (2)")
            assertEquals("RimWorld - 2 active mods\n1. Camera+\n2. Fix (local)", clip(sc).replace(Regex("1\\. .*"), "1. Camera+"))
            // and back, by real taps
            sc.onActivity { invoke(it, "showInstances") }; Thread.sleep(1200); shot("pick2")
            inst.runOnMainSync { all().first { it.text.startsWith("(   )") }.let { (it.parent as View).performClick() } }; Thread.sleep(600); tapText("Use"); idle(sc)
            t = summary(sc); File(ctx.filesDir, "trace.txt").appendText(t + "\n--\n"); shot("back")
            assertEquals(t, true, t.contains("2 of 3 mods · 1 off · 1 local"))
            val b = ModStore(ctx).load().filter { it.game == "rimworld" }
            assertEquals(2, b.size); assertEquals(1767000000000, b.first { it.workshopId == "2009463077" }.lastUpdated)
            assertEquals(true, b.all { it.sourceUri == oriMods })
        }
    }
}
