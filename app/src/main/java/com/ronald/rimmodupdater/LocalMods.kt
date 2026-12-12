package com.ronald.rimmodupdater

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * local_mods: gudang mod lokal (buatan sendiri / dari luar Steam) untuk RimWorld.
 * Zip disimpan di folder pilihan pengguna:  <root>/<packageId>/v<versi>.zip  (maks. [KEEP] versi per mod).
 * Catatan per mod (versi terpasang, nama folder di Mods) disimpan di prefs.
 */
object LocalMods {
    const val KEEP = 3
    private const val PREFS = "local_mods"

    class Record(
        val packageId: String,
        var name: String,
        var version: String,
        var folder: String,
        var installedAt: Long,
    ) {
        fun toJson() = JSONObject().put("pkg", packageId).put("name", name).put("ver", version).put("folder", folder).put("at", installedAt)
    }

    /** Isi satu mod dari zip / folder: folder sementara yang berisi About/About.xml. */
    class Found(val root: File, val packageId: String, val name: String, val version: String)

    // ---------- catatan

    fun treeUri(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tree", null)
    fun setTree(ctx: Context, uri: String) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tree", uri).apply()

    fun load(ctx: Context): MutableList<Record> = try {
        val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("records", "[]"))
        MutableList(a.length()) { i ->
            val o = a.getJSONObject(i)
            Record(o.getString("pkg"), o.optString("name"), o.optString("ver"), o.optString("folder"), o.optLong("at"))
        }
    } catch (_: Exception) {
        mutableListOf()
    }

    fun save(ctx: Context, list: List<Record>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("records", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
        refreshExcluded(ctx)
    }

    /** Nama folder mod lokal di folder Mods: tidak ikut daftar mod Workshop (dipanggil saat start & simpan). */
    fun refreshExcluded(ctx: Context) {
        PlayTime.localFolders = load(ctx).map { it.folder.lowercase() }.filter { it.isNotBlank() }.toSet()
    }

    // ---------- baca mod

    private fun aboutXml(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("About", true) }
            ?.listFiles()?.firstOrNull { it.isFile && it.name.equals("About.xml", true) }

    private fun tag(xml: String, t: String) = xml.substringAfter("<$t>", "").substringBefore("</$t>", "").trim().ifBlank { null }

    /** Semua mod di dalam folder hasil ekstrak (satu zip bisa berisi beberapa mod). Maks. 4 tingkat. */
    fun findMods(base: File): List<Found> {
        val out = mutableListOf<Found>()
        fun walk(dir: File, depth: Int) {
            val about = aboutXml(dir)
            if (about != null) {
                val xml = about.readText()
                val pkg = ModReplace.packageIdIn(xml) ?: return
                val ver = tag(xml, "modVersion") ?: java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
                out += Found(dir, pkg, tag(xml, "name") ?: dir.name, ver.replace(Regex("[^0-9A-Za-z._-]"), "_"))
                return
            }
            if (depth >= 4) return
            dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith("__MACOSX") }?.forEach { walk(it, depth + 1) }
        }
        walk(base, 0)
        return out
    }

    // ---------- simpan zip

    private fun dirFor(ctx: Context, pkg: String, create: Boolean): DocumentFile? {
        val root = treeUri(ctx)?.let { DocumentFile.fromTreeUri(ctx, Uri.parse(it)) } ?: return null
        return root.findFile(pkg) ?: if (create) root.createDirectory(pkg) else null
    }

    /** Zip folder mod ke <root>/<pkg>/v<ver>.zip (versi sama ditimpa), lalu buang versi lama di atas [KEEP]. */
    fun store(ctx: Context, f: Found) {
        val dir = dirFor(ctx, f.packageId, create = true) ?: throw Exception(tr("Folder local_mods tidak bisa dibuka. Pilih ulang foldernya.", "Can't open the local_mods folder. Choose it again."))
        val name = "v${f.version}.zip"
        dir.findFile(name)?.delete()
        val doc = dir.createFile("application/zip", name) ?: throw Exception(tr("Gagal membuat file zip", "Couldn't create the zip file"))
        // sebagian penyedia file menambah ".zip" sendiri: rapikan nama kalau jadi ".zip.zip"
        ctx.contentResolver.openOutputStream(doc.uri)?.use { os ->
            ZipOutputStream(os.buffered()).use { z ->
                val top = f.root.name
                f.root.walkTopDown().filter { it.isFile }.forEach { file ->
                    z.putNextEntry(ZipEntry(top + "/" + file.relativeTo(f.root).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
        } ?: throw Exception(tr("Gagal menulis zip", "Couldn't write the zip"))
        if (doc.name?.endsWith(".zip.zip") == true) try { doc.renameTo(name) } catch (_: Exception) {}
        prune(dir)
    }

    private fun prune(dir: DocumentFile) {
        dir.listFiles().filter { it.isFile && it.name?.endsWith(".zip", true) == true }
            .sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.delete() }
    }

    /** Versi tersimpan, terbaru dulu. */
    fun versions(ctx: Context, pkg: String): List<DocumentFile> =
        dirFor(ctx, pkg, create = false)?.listFiles()
            ?.filter { it.isFile && it.name?.endsWith(".zip", true) == true }
            ?.sortedByDescending { it.lastModified() }.orEmpty()

    fun versionName(doc: DocumentFile) = doc.name.orEmpty().removeSuffix(".zip").removeSuffix(".zip").removePrefix("v")

    /** Ekstrak satu zip versi tersimpan ke folder sementara. */
    fun extract(ctx: Context, doc: DocumentFile): Found {
        val base = ModReplace.fromZip(ctx, doc.uri)
        return findMods(base).firstOrNull() ?: throw Exception(tr("Zip ini tidak berisi mod (About/About.xml)", "This zip has no mod (About/About.xml)"))
    }

    fun deleteZips(ctx: Context, pkg: String) {
        dirFor(ctx, pkg, create = false)?.delete()
    }

    // ---------- pasang ke folder Mods

    /** Folder di Mods dengan packageId [pkg] (kalau mod ini sudah pernah dipasang dengan nama lain). */
    fun findInstalled(ctx: Context, modsRoot: DocumentFile, pkg: String): String? =
        modsRoot.listFiles().firstOrNull { it.isDirectory && ModReplace.packageIdOf(ctx, it) == pkg }?.name

    fun install(ctx: Context, modsRoot: DocumentFile, f: Found, folder: String) {
        ModFiles.writeNewFolder(ctx, modsRoot, folder, f.root, {})
    }

    fun isInstalled(modsFolders: Set<String>, r: Record) = r.folder.lowercase() in modsFolders
}
