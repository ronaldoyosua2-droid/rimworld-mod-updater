package com.ronald.rimmodupdater

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
            sc.onActivity { list.scrollTo(0, 700); before = list.height }
            Thread.sleep(300)
            shot("before")
            busy(true)
            // startBackground bisa memunculkan izin notifikasi / baterai: tutup
            Thread.sleep(1200)
            repeat(2) {
                if (!a.hasWindowFocus()) { shot("dialog"); inst.uiAutomation.executeShellCommand("input keyevent 4"); Thread.sleep(900) }
            }
            busy(false)
            sc.onActivity { panel.hide() }
            Thread.sleep(3800)
            shot("idle")
            busy(true)
            sc.onActivity {
                panel.start("UPDATE · 3 MODS", "Connecting to Steam…", "LOGIN")
                panel.items(listOf("RimMarket" to ProgressPanel.ItemState.CURRENT, "IsoRim Compatibility" to ProgressPanel.ItemState.PENDING, "Harmony" to ProgressPanel.ItemState.PENDING))
            }
            shot("open1"); shot("open2"); shot("open3"); shot("open4")
            Thread.sleep(1000)
            sc.onActivity {
                panel.caption("UPDATE · 2 OF 3"); panel.title("IsoRim Compatibility - [sbz] Fridge"); panel.badge("DOWNLOAD"); panel.fraction(0.42f)
                panel.stats("12/25" to "file", "4.1 MB" to "of 9.4 MB", "3.2 MB/s" to "speed", "~2s" to "left")
                panel.detail("Download 4.1 MB / 9.4 MB")
                repeat(9) { panel.log("GET", "cache$it-sgp1 /chunk/3f9a0b17…c2d$it") }
                panel.items(listOf("RimMarket" to ProgressPanel.ItemState.DONE, "IsoRim Compatibility" to ProgressPanel.ItemState.CURRENT, "Harmony" to ProgressPanel.ItemState.PENDING))
            }
            Thread.sleep(1800)
            shot("expanded")
            var big = 0; var small = 0
            sc.onActivity { big = list.height }
            // ketukan sungguhan di kapsul
            val loc = IntArray(2)
            sc.onActivity { panel.island.getLocationOnScreen(loc) }
            fun tap(dy: Int) { inst.uiAutomation.executeShellCommand("input tap 540 ${loc[1] + dy}"); Thread.sleep(2200) }
            tap(60)
            sc.onActivity { small = list.height }
            shot("small")
            assertTrue("tap did not shrink", !panel.island.expanded)
            tap(60)
            assertTrue("tap did not expand", panel.island.expanded)
            // ketuk di terminal juga mengecilkan
            tap(700)
            println("terminal tap shrinks: ${!panel.island.expanded}")
            val term = !panel.island.expanded
            var y0 = 0
            sc.onActivity {
                y0 = list.scrollY
                panel.items(listOf("RimMarket" to ProgressPanel.ItemState.DONE, "IsoRim Compatibility" to ProgressPanel.ItemState.FAILED, "Harmony" to ProgressPanel.ItemState.DONE))
                panel.caption("UPDATE · DONE"); panel.title("2 of 3 succeeded"); panel.badge("DONE"); panel.fraction(1f); panel.stats()
            }
            busy(false)
            Thread.sleep(1300)
            shot("failed")
            Thread.sleep(1250); shot("close1"); shot("close2"); shot("close3")
            Thread.sleep(2500)
            shot("after")
            var after = 0; var y1 = 0
            sc.onActivity { after = list.height; y1 = list.scrollY }
            busy(true); sc.onActivity { panel.title("Reading folder…") }; Thread.sleep(1600); shot("again_small")
            sc.onActivity { panel.title("All up to date"); panel.fraction(1f) }; busy(false); Thread.sleep(1300); shot("ok")
            Thread.sleep(3500)
            File(ctx.filesDir, "result.txt").writeText("list before=$before expanded=$big small=$small after=$after scroll=$y0->$y1 terminalTap=$term gone=${panel.island.visibility == View.GONE}\n")
            assertEquals(before, after)
            assertEquals(y0, y1)
        }
    }
}
