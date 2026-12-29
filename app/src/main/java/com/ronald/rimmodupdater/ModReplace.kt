package com.ronald.rimmodupdater

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.zip.ZipInputStream

/** REPLACE: ganti isi mod (RimWorld) dari zip / folder di HP, tanpa folder dobel. */
object ModReplace {

    private fun workDir(ctx: Context) = File(ctx.cacheDir, "replace").apply { deleteRecursively(); mkdirs() }

    /** Ekstrak zip ke folder sementara (aman dari path "../"). */
    fun fromZip(ctx: Context, uri: Uri): File {
        val base = workDir(ctx)
        val root = base.canonicalPath + File.separator
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(base, e.name)
                    if (!f.canonicalPath.startsWith(root)) throw Exception("bad zip entry: ${e.name}")
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { z.copyTo(it) }
                    }
                }
            }
        } ?: throw Exception(tr("Zip tidak bisa dibuka", "Can't open the zip"))
        return base
    }

    /** Salin folder pilihan (SAF) ke folder sementara. */
    fun fromTree(ctx: Context, uri: Uri): File {
        val base = workDir(ctx)
        val src = DocumentFile.fromTreeUri(ctx, uri) ?: throw Exception(tr("Folder tidak bisa dibuka", "Can't open the folder"))
        fun copy(d: DocumentFile, out: File) {
            d.listFiles().forEach { c ->
                val name = c.name ?: return@forEach
                val dest = File(out, name)
                if (!dest.canonicalPath.startsWith(base.canonicalPath)) return@forEach
                if (c.isDirectory) { dest.mkdirs(); copy(c, dest) } else {
                    ctx.contentResolver.openInputStream(c.uri)?.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                }
            }
        }
        val top = File(base, src.name ?: "mod").apply { mkdirs() }
        copy(src, top)
        return base
    }

    /** Folder yang berisi About/About.xml (zip sering berisi folder di dalam folder). Maks. 4 tingkat. */
    fun findModRoot(dir: File): File? {
        var level = listOf(dir)
        repeat(5) {
            level.firstOrNull { aboutXml(it) != null }?.let { return it }
            level = level.flatMap { it.listFiles()?.filter { f -> f.isDirectory && !f.name.startsWith("__MACOSX") }.orEmpty() }
            if (level.isEmpty()) return null
        }
        return null
    }

    private fun aboutXml(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("About", true) }
            ?.listFiles()?.firstOrNull { it.isFile && it.name.equals("About.xml", true) }

    private val XML_SKIP = Regex("""<!--.*?-->|<!\[CDATA\[.*?]]>|<\?.*?\?>""", RegexOption.DOT_MATCHES_ALL)
    private val XML_TAG = Regex("""<(/?)([A-Za-z_][\w.\-]*)(?:\s[^<>]*?)?(/?)>""")

    /**
     * packageId milik mod itu sendiri: yang langsung di dalam <ModMetaData>.
     * packageId di dalam modDependencies (syarat, mis. Harmony) sering tertulis lebih dulu dan harus dilewati.
     */
    fun packageIdIn(xml: String): String? {
        val text = XML_SKIP.replace(xml, "")
        val open = ArrayList<String>()
        var from = 0
        for (t in XML_TAG.findAll(text)) {
            val name = t.groupValues[2].lowercase()
            if (t.groupValues[1].isEmpty()) {
                if (t.groupValues[3].isEmpty()) { open += name; from = t.range.last + 1 }
                continue
            }
            if (open.size == 2 && open[1] == "packageid" && name == "packageid")
                text.substring(from, t.range.first).trim().lowercase().ifBlank { null }?.let { return it }
            // penutup tanpa pembuka (XML tidak rapi) diabaikan
            val at = open.lastIndexOf(name)
            if (at >= 0) while (open.size > at) open.removeAt(open.size - 1)
        }
        return null
    }

    fun packageIdOf(root: File): String? = aboutXml(root)?.let { packageIdIn(it.readText()) }

    /** packageId mod yang terpasang (folder SAF). */
    fun packageIdOf(ctx: Context, modDir: DocumentFile): String? = try {
        val about = modDir.listFiles().firstOrNull { it.isDirectory && it.name.equals("About", true) }
        val xml = about?.listFiles()?.firstOrNull { it.isFile && it.name.equals("About.xml", true) }
        xml?.let { x -> ctx.contentResolver.openInputStream(x.uri)?.bufferedReader()?.use { packageIdIn(it.readText()) } }
    } catch (_: Exception) {
        null
    }

    /** Folder lain di folder Mods dengan packageId yang sama (salinan dobel). */
    fun duplicates(ctx: Context, modsRoot: DocumentFile, pkg: String, except: String): List<String> =
        modsRoot.listFiles().filter { it.isDirectory && !it.name.equals(except, true) }
            .filter { packageIdOf(ctx, it) == pkg }
            .mapNotNull { it.name }
}
