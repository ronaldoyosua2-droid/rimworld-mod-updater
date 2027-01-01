package com.ronald.rimmodupdater

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/** Satu RimWorld (instance RimDroid, atau RimDroid hasil clone) dengan daftar modnya sendiri. */
class RimInstance(
    val id: String,
    /** Folder Mods-nya. */
    var mods: String,
    /** Folder yang berisi ModsConfig.xml; null = belum ditemukan. */
    var active: String? = null,
    /** Folder hasil untuk mod dari link; null = belum diatur. */
    var out: String? = null,
)

object Instances {
    private val IN_INSTANCES = Regex("""^(.*?\binstances/[^/]+)""")

    /** Penanda instance dari folder mana pun di dalamnya (…/instances/<nama>/…); null kalau bukan di dalam "instances". */
    fun strictKey(uri: Uri): String? = IN_INSTANCES.find(ModFiles.rootDocId(uri))?.let { "${uri.authority}|${it.groupValues[1]}" }

    /** Seperti [strictKey], tapi folder di luar "instances" memakai jalurnya sendiri (tanpa /Mods). */
    fun key(uri: Uri): String = strictKey(uri) ?: "${uri.authority}|" + ModFiles.rootDocId(uri).trimEnd('/').replace(Regex("""(?i)/mods$"""), "")

    /** "RimDroid Clone · RimWorld-1.7": nama aplikasi pemilik folder + nama instance. */
    fun label(ctx: Context, modsUri: String): String {
        val uri = Uri.parse(modsUri)
        val name = key(uri).substringAfter('|').trimEnd('/').substringAfterLast('/').substringAfterLast(':').ifBlank { "Mods" }
        val app = uri.authority?.takeIf { it != "com.android.externalstorage.documents" }?.let { a ->
            try { ctx.packageManager.resolveContentProvider(a, 0)?.applicationInfo?.loadLabel(ctx.packageManager)?.toString() } catch (_: Exception) { null }
        }
        return if (app.isNullOrBlank()) name else "$app · $name"
    }

    /** Folder Mods dari folder yang dipilih (folder instance atau folder Mods itu sendiri); null kalau tidak ada. */
    fun findMods(ctx: Context, picked: Uri): Uri? {
        val top = ModFiles.rootDocId(picked)
        if (top.trimEnd('/').substringAfterLast('/').substringAfterLast(':').equals("mods", true)) return picked
        val kids = ModFiles.children(ctx, picked, top)
        kids.firstOrNull { it.isDir && it.name.equals("Mods", true) }?.let { return DocumentsContract.buildDocumentUriUsingTree(picked, it.id) }
        // folder berisi mod dengan nama lain
        val isMods = kids.filter { it.isDir }.take(12).any { d -> ModFiles.children(ctx, picked, d.id).any { it.isDir && it.name.equals("About", true) } }
        return if (isMods) picked else null
    }
}
