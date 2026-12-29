package com.ronald.rimmodupdater

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/**
 * Mod yang aktif di dalam game, dibaca dari file daftar milik game (tidak pernah diubah):
 * RimWorld Config/ModsConfig.xml, Zomboid mods/default.txt, Kenshi data/mods.cfg.
 */
object ActiveMods {
    const val UNKNOWN = -1
    const val OFF = 0
    const val ON = 1

    fun fileName(g: Game) = when (g) {
        Game.RIMWORLD -> "ModsConfig.xml"
        Game.ZOMBOID -> "default.txt"
        Game.KENSHI -> "mods.cfg"
    }

    /**
     * Folder yang boleh ditelusuri dari folder pilihan pengguna untuk menemukan file daftar.
     * RimDroid: instances/RimWorld-1.7/unity3d/Ludeon Studios/RimWorld by Ludeon Studios/Config/ModsConfig.xml
     */
    private val steps = mapOf(
        Game.RIMWORLD to setOf("config", "savedata", "rimworld by ludeon studios", "ludeon studios", "unity3d"),
        Game.ZOMBOID to setOf("zomboid", "mods"),
        Game.KENSHI to setOf("data"),
    )

    /** Isi daftar mod aktif (huruf kecil), atau null kalau teksnya bukan file daftar game itu. */
    fun parse(g: Game, text: String): Set<String>? = when (g) {
        Game.RIMWORLD -> Regex("""<activeMods>(.*?)</activeMods>""", RegexOption.DOT_MATCHES_ALL).find(text)?.let { m ->
            Regex("""<li>\s*(.*?)\s*</li>""", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1])
                .map { it.groupValues[1].lowercase().removeSuffix("_steam") }.filter { it.isNotEmpty() }.toSet()
        }
        // "mod = NamaId," — Build 42 menulis "\NamaId"
        Game.ZOMBOID -> if (!Regex("""(?mi)^\s*mods\s*\{?\s*$""").containsMatchIn(text)) null else
            Regex("""(?mi)^\s*mod\s*=\s*([^,\r\n]+)""").findAll(text)
                .map { it.groupValues[1].trim().substringAfterLast('\\').lowercase() }.filter { it.isNotEmpty() }.toSet()
        // satu "<Nama>.mod" per baris
        Game.KENSHI -> text.removePrefix("\uFEFF").lines().map { it.trim().lowercase() }.filter { it.endsWith(".mod") }.map { it.removeSuffix(".mod") }.toSet()
    }

    /** Nama mod ini di file daftar game; kosong = tidak diketahui. Kenshi: nama file .mod atau nama foldernya. */
    fun keysOf(g: Game, m: ModEntry): List<String> = when (g) {
        Game.RIMWORLD -> listOf(m.packageId)
        Game.ZOMBOID -> listOf(m.modId)
        Game.KENSHI -> listOf(m.name, m.subPath)
    }.map { it.trim().removePrefix("\\").lowercase() }.filter { it.isNotBlank() }

    /** ID mod dari folder mod Zomboid (mod.info di akar, atau di folder versi seperti 42/ dan common/). */
    fun zomboidIds(ctx: Context, root: Uri, folders: Set<String>): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            ModFiles.children(ctx, root, ModFiles.rootDocId(root)).filter { it.isDir && it.name in folders }.forEach { d ->
                try {
                    val kids = ModFiles.children(ctx, root, d.id)
                    val info = kids.firstOrNull { !it.isDir && it.name.equals("mod.info", true) }
                        ?: kids.filter { it.isDir && (it.name.firstOrNull()?.isDigit() == true || it.name.equals("common", true)) }.sortedByDescending { it.name }
                            .firstNotNullOfOrNull { v -> ModFiles.children(ctx, root, v.id).firstOrNull { !it.isDir && it.name.equals("mod.info", true) } }
                        ?: return@forEach
                    ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(root, info.id))?.bufferedReader()?.use { r ->
                        Regex("""(?mi)^\s*id\s*=\s*([^\r\n]+)""").find(r.readText())?.groupValues?.get(1)?.trim()
                    }?.let { out[d.name] = it }
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            AppLog.w("mod.info gagal dibaca: ${e.message}")
        }
        return out
    }

    /** Cari dan baca file daftar di bawah folder [tree]; null kalau tidak ada / tidak terbaca. */
    fun read(ctx: Context, g: Game, tree: Uri): Set<String>? = try {
        val file = find(ctx, tree, DocumentsContract.getTreeDocumentId(tree), g, 5)
        file?.let { id ->
            ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                ?.bufferedReader()?.use { parse(g, it.readText()) }
        }
    } catch (e: Exception) {
        AppLog.w("Daftar mod aktif ${g.key} tidak terbaca: ${e.message}")
        null
    }

    private fun find(ctx: Context, tree: Uri, dir: String, g: Game, depth: Int): String? {
        val kids = ModFiles.children(ctx, tree, dir)
        kids.firstOrNull { !it.isDir && it.name.equals(fileName(g), true) }?.let { return it.id }
        if (depth == 0) return null
        return kids.filter { it.isDir && it.name.lowercase() in steps.getValue(g) }.firstNotNullOfOrNull { find(ctx, tree, it.id, g, depth - 1) }
    }

    /** RimWorld: packageId tiap folder mod di [root] yang diminta (sekali baca, lalu disimpan di daftar mod). */
    fun packageIds(ctx: Context, root: Uri, folders: Set<String>): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            ModFiles.children(ctx, root, ModFiles.rootDocId(root)).filter { it.isDir && it.name in folders }.forEach { d ->
                try {
                    val about = ModFiles.children(ctx, root, d.id).firstOrNull { it.isDir && it.name.equals("About", true) } ?: return@forEach
                    val xml = ModFiles.children(ctx, root, about.id).firstOrNull { !it.isDir && it.name.equals("About.xml", true) } ?: return@forEach
                    ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(root, xml.id))
                        ?.bufferedReader()?.use { ModReplace.packageIdIn(it.readText()) }?.let { out[d.name] = it }
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            AppLog.w("packageId gagal dibaca: ${e.message}")
        }
        return out
    }
}
