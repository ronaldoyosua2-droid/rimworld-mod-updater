package com.ronald.rimmodupdater

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class IslandShots {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private var n = 0
    private fun shot(name: String) {
        val b = inst.uiAutomation.takeScreenshot()
        val s = Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), 400, 400 * b.height / b.width, true)
        File(inst.targetContext.filesDir, "shot_%02d_$name.jpg".format(n++)).outputStream().use { s.compress(Bitmap.CompressFormat.JPEG, 82, it) }
    }
    private fun get(o: Any, f: String): Any? = o.javaClass.getDeclaredField(f).apply { isAccessible = true }.get(o)
    private fun get(act: MainActivity) = get(act, "updateBanner")
    private fun scrolls(v: View, out: MutableList<ScrollView> = mutableListOf()): List<ScrollView> {
        if (v is ScrollView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) scrolls(v.getChildAt(i), out)
        return out
    }

    @Test fun run() {
        val ctx = inst.targetContext
        val mods = (1..40).map { ModEntry("38267231%02d".format(it), listOf("RimMarket", "IsoRim Compatibility - [sbz] Fridge", "Harmony", "Allow Tool")[it % 4] + " $it", "folder", "content://x", "m$it", status = if (it < 4) "Update available!" else "Up to date", updateAvailable = it < 4) }
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            lateinit var a: MainActivity
            lateinit var panel: ProgressPanel
            lateinit var list: ScrollView
            fun busy(b: Boolean) = sc.onActivity { it.javaClass.getDeclaredMethod("setBusy", Boolean::class.java, String::class.java).apply { isAccessible = true }.invoke(it, b, null) }
            Thread.sleep(6000)
            sc.onActivity { act ->
                a = act
                @Suppress("UNCHECKED_CAST") (get(act, "mods") as MutableList<ModEntry>).addAll(mods)
                act.javaClass.getDeclaredMethod("doRenderList").apply { isAccessible = true }.invoke(act)
                panel = get(act, "panel") as ProgressPanel
                list = scrolls(act.window.decorView).first { s -> (get(act, "listContainer") as View).parent === s }
            }
            Thread.sleep(800)
            var before = 0
            sc.onActivity { list.scrollTo(0, 700); before = list.height; (get(act = it) as View).visibility = View.GONE }
            Thread.sleep(300)
            shot("before")
            busy(true)
            // startBackground bisa memunculkan izin notifikasi / baterai: tutup
            Thread.sleep(1200)
            fun scale(v: Int) { inst.uiAutomation.executeShellCommand("settings put global animator_duration_scale $v"); Thread.sleep(1500) }
            scale(12)
            sc.onActivity { panel.start("UPDATE · 2 OF 3", "IsoRim Compatibility", "DOWNLOAD"); panel.fraction(0.4f); panel.items(listOf("RimMarket" to ProgressPanel.ItemState.DONE)) }
            repeat(12) { shot("in"); Thread.sleep(250) }
            Thread.sleep(9000)
            sc.onActivity { panel.island.toggle() }
            repeat(8) { shot("shrink"); Thread.sleep(250) }
            Thread.sleep(9000)
            sc.onActivity { panel.hide() }
            repeat(12) { shot("out"); Thread.sleep(250) }
            scale(1)
        }
    }
}
