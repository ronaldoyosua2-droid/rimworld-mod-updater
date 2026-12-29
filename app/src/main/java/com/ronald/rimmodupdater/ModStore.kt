package com.ronald.rimmodupdater

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Satu mod yang dipantau aplikasi. */
data class ModEntry(
    var workshopId: String,
    var name: String,
    /** "folder" = folder mod (bisa diupdate langsung), "zip" = file zip, "none" = cuma dari link/ID. */
    var sourceType: String,
    /** Untuk folder: URI tree yang dipilih. Untuk zip: URI dokumen zip. */
    var sourceUri: String? = null,
    /** Untuk folder: nama sub-folder di dalam tree ("" kalau tree-nya sendiri adalah mod). */
    var subPath: String = "",
    /** Untuk zip: awalan folder di dalam zip, misal "NamaMod/". */
    var zipPrefix: String = "",
    /** Waktu versi lokal (detik epoch). 0 = tidak diketahui. */
    var localTime: Long = 0,
    var remoteTime: Long = 0,
    var remoteTitle: String? = null,
    var status: String = "Belum dicek",
    var updateAvailable: Boolean = false,
    /** Versi konten Workshop yang terpasang ("" = belum diketahui). */
    var installedVersion: String = "",
    /** Versi konten terbaru di Workshop. */
    var remoteVersion: String = "",
    /** Ukuran mod di Workshop (byte). */
    var remoteSize: Long = 0,
    /** Jumlah file mod di Workshop (dari cek isi). */
    var remoteFileCount: Int = 0,
    /** Game: "rimworld" / "zomboid" / "kenshi". */
    var game: String = "rimworld",
    /** Awalan folder mod ini di dalam item Workshop (Zomboid: "mods/<Folder>/", RimWorld: ""). */
    var contentPrefix: String = "",
    /** Zomboid: "id=" dari mod.info (dipakai untuk mencari ID Workshop). */
    var modId: String = "",
    /** Isi lokal sudah pernah dicocokkan dengan item Workshop ini (cek ID salah). */
    var coverageChecked: Boolean = false,
    /** Kapan mod ini terakhir diupdate lewat aplikasi (ms epoch, 0 = belum pernah) & jumlah file yang disalin. */
    var lastUpdated: Long = 0,
    var lastUpdatedFiles: Int = 0,
    /** Baru ditemukan saat folder dibaca ulang (label NEW sampai dicek). */
    var isNew: Boolean = false,
    /** Mod tidak publik di Workshop (alpha / hidden / private): ditandai pink. */
    var isPrivate: Boolean = false,
    /** Kenshi: mod berisi .dll (plugin RE_Kenshi), tidak jalan di KenshiDroid. */
    var hasDll: Boolean = false,
    /** RimWorld: packageId dari About.xml ("" = belum dibaca). */
    var packageId: String = "",
    /** Aktif di dalam game: [ActiveMods.ON] / OFF / UNKNOWN. */
    var active: Int = ActiveMods.UNKNOWN,
    /** Pertama kali dipasang (ms epoch). 0 = belum dicari, -1 = tidak bisa diketahui. */
    var installedAt: Long = 0,
    /** [installedAt] hanya perkiraan dari tanggal file tertua di folder mod. */
    var installedEst: Boolean = false,
) {
    /** Zomboid: satu item Workshop bisa berisi banyak mod, jadi tampilkan nama mod lokal. */
    val displayName: String
        get() = if (game == "zomboid") name else remoteTitle?.takeIf { it.isNotBlank() } ?: name

    fun toJson(): JSONObject = JSONObject().apply {
        put("workshopId", workshopId)
        put("name", name)
        put("sourceType", sourceType)
        put("sourceUri", sourceUri ?: "")
        put("subPath", subPath)
        put("zipPrefix", zipPrefix)
        put("localTime", localTime)
        put("remoteTime", remoteTime)
        put("remoteTitle", remoteTitle ?: "")
        put("status", status)
        put("updateAvailable", updateAvailable)
        put("installedVersion", installedVersion)
        put("remoteVersion", remoteVersion)
        put("remoteSize", remoteSize)
        put("remoteFileCount", remoteFileCount)
        put("game", game)
        put("contentPrefix", contentPrefix)
        put("modId", modId)
        put("coverageChecked", coverageChecked)
        put("lastUpdated", lastUpdated)
        put("lastUpdatedFiles", lastUpdatedFiles)
        put("isNew", isNew)
        put("isPrivate", isPrivate)
        put("hasDll", hasDll)
        put("packageId", packageId)
        put("active", active)
        put("installedAt", installedAt)
        put("installedEst", installedEst)
    }

    companion object {
        fun fromJson(o: JSONObject) = ModEntry(
            workshopId = o.optString("workshopId"),
            name = o.optString("name"),
            sourceType = o.optString("sourceType", "none"),
            sourceUri = o.optString("sourceUri").ifBlank { null },
            subPath = o.optString("subPath"),
            zipPrefix = o.optString("zipPrefix"),
            localTime = o.optLong("localTime"),
            remoteTime = o.optLong("remoteTime"),
            remoteTitle = o.optString("remoteTitle").ifBlank { null },
            status = o.optString("status", "Belum dicek"),
            updateAvailable = o.optBoolean("updateAvailable"),
            installedVersion = o.optString("installedVersion"),
            remoteVersion = o.optString("remoteVersion"),
            remoteSize = o.optLong("remoteSize"),
            remoteFileCount = o.optInt("remoteFileCount"),
            game = o.optString("game", "rimworld").ifBlank { "rimworld" },
            contentPrefix = o.optString("contentPrefix"),
            modId = o.optString("modId"),
            coverageChecked = o.optBoolean("coverageChecked"),
            lastUpdated = o.optLong("lastUpdated"),
            lastUpdatedFiles = o.optInt("lastUpdatedFiles"),
            isNew = o.optBoolean("isNew"),
            isPrivate = o.optBoolean("isPrivate"),
            hasDll = o.optBoolean("hasDll"),
            packageId = o.optString("packageId"),
            active = o.optInt("active", ActiveMods.UNKNOWN),
            installedAt = o.optLong("installedAt"),
            installedEst = o.optBoolean("installedEst"),
        )
    }
}

class ModStore(context: Context) {
    private val prefs = context.getSharedPreferences("mods", Context.MODE_PRIVATE)

    fun load(): MutableList<ModEntry> {
        val raw = prefs.getString("list", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { ModEntry.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun save(list: List<ModEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    var currentGame: String
        get() = prefs.getString("game", "rimworld") ?: "rimworld"
        set(v) = prefs.edit().putString("game", v).apply()

    /** Folder hasil per game (mod dari link). */
    fun outputFor(game: String): String? = prefs.getString("outputTree_$game", null)
        ?: if (game == "rimworld") prefs.getString("outputTree", null) else null

    fun setOutputFor(game: String, uri: String) = prefs.edit().putString("outputTree_$game", uri).apply()

    /** Folder mod tambahan per game (Kenshi: folder Workshop di samping folder mods). */
    fun extraFor(game: String): String? = prefs.getString("extraTree_$game", null)
    fun setExtraFor(game: String, uri: String?) = prefs.edit().putString("extraTree_$game", uri).apply()

    /** Folder Saves game (untuk played_time). */
    fun savesFor(game: String): String? = prefs.getString("savesTree_$game", null)
    fun setSavesFor(game: String, uri: String) = prefs.edit().putString("savesTree_$game", uri).apply()

    /** Folder berisi file daftar mod aktif, kalau dipilih sendiri (mis. Config RimWorld). */
    fun activeTreeFor(game: String): String? = prefs.getString("activeTree_$game", null)
    fun setActiveTreeFor(game: String, uri: String) = prefs.edit().putString("activeTree_$game", uri).apply()

    /** Ringkasan per game: (waktu ms, jumlah mod). */
    fun lastScan(game: String): Pair<Long, Int> = prefs.getLong("lastScan_$game", 0) to prefs.getInt("lastScanN_$game", 0)
    fun setLastScan(game: String, n: Int) = prefs.edit().putLong("lastScan_$game", System.currentTimeMillis()).putInt("lastScanN_$game", n).apply()
    fun lastUpdate(game: String): Pair<Long, Int> = prefs.getLong("lastUpd_$game", 0) to prefs.getInt("lastUpdN_$game", 0)
    fun setLastUpdate(game: String, n: Int) = prefs.edit().putLong("lastUpd_$game", System.currentTimeMillis()).putInt("lastUpdN_$game", n).apply()

    var outputTreeUri: String?
        get() = prefs.getString("outputTree", null)
        set(v) = prefs.edit().putString("outputTree", v).apply()
}
