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
    fun setActiveTreeFor(game: String, uri: String?) = prefs.edit().putString("activeTree_$game", uri).apply()

    /** Ringkasan per game: (waktu ms, jumlah mod). */
    fun lastScan(game: String): Pair<Long, Int> = prefs.getLong("lastScan_$game", 0) to prefs.getInt("lastScanN_$game", 0)
    fun setLastScan(game: String, n: Int) = prefs.edit().putLong("lastScan_$game", System.currentTimeMillis()).putInt("lastScanN_$game", n).apply()
    fun lastUpdate(game: String): Pair<Long, Int> = prefs.getLong("lastUpd_$game", 0) to prefs.getInt("lastUpdN_$game", 0)
    fun setLastUpdate(game: String, n: Int) = prefs.edit().putLong("lastUpd_$game", System.currentTimeMillis()).putInt("lastUpdN_$game", n).apply()

    // ---------- instance RimWorld (asli / clone): hanya satu yang dipakai, daftar yang lain disimpan terpisah

    /** Instance RimWorld yang dipakai; "" = belum ada. */
    val instanceId: String get() = prefs.getString("rwInstance", "") ?: ""

    fun instances(): List<RimInstance> = try {
        val a = JSONArray(prefs.getString("rwInstances", "[]"))
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            RimInstance(o.getString("id"), o.getString("mods"), o.optString("active").ifBlank { null }, o.optString("out").ifBlank { null })
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun instancesJson(l: List<RimInstance>) = JSONArray().apply {
        l.forEach { put(JSONObject().put("id", it.id).put("mods", it.mods).put("active", it.active ?: "").put("out", it.out ?: "")) }
    }.toString()

    /** Simpan daftar instance; yang sedang dipakai ditentukan [current]. */
    fun saveInstances(l: List<RimInstance>, current: String = instanceId) =
        prefs.edit().putString("rwInstances", instancesJson(l)).putString("rwInstance", current).apply()

    /** Daftar mod milik instance yang sedang tidak dipakai. */
    fun instanceMods(id: String): List<ModEntry> = try {
        val a = JSONObject(prefs.getString("rwInst_$id", "{}") ?: "{}").optJSONArray("list")
        if (a == null) emptyList() else List(a.length()) { ModEntry.fromJson(a.getJSONObject(it)) }
    } catch (_: Exception) {
        emptyList()
    }

    fun setInstanceMods(id: String, l: List<ModEntry>) =
        prefs.edit().putString("rwInst_$id", JSONObject().put("list", JSONArray().apply { l.forEach { put(it.toJson()) } }).toString()).apply()

    /**
     * Pindah ke instance [to]: daftar & catatan instance sekarang disimpan, milik [to] dipasang. Semua dalam satu kali simpan.
     * Hasil: daftar mod lengkap yang baru (game lain tidak berubah).
     */
    fun switchInstance(all: List<ModEntry>, to: String): List<ModEntry> {
        val g = Game.RIMWORLD.key
        val cur = instanceId
        if (cur == to) return all
        val l = instances()
        val target = l.first { it.id == to }
        val (rim, other) = all.partition { it.game == g }
        val data = JSONObject(prefs.getString("rwInst_$to", "{}") ?: "{}")
        val arr = data.optJSONArray("list") ?: JSONArray()
        // belum ada instance sebelumnya: mod yang sudah ada ikut instance pertama
        val next = (if (cur.isEmpty()) rim else emptyList()) + List(arr.length()) { ModEntry.fromJson(arr.getJSONObject(it)) }
        val e = prefs.edit()
        l.firstOrNull { it.id == cur }?.let { c ->
            c.active = activeTreeFor(g)
            c.out = outputFor(g)
            val (st, sn) = lastScan(g)
            val (ut, un) = lastUpdate(g)
            e.putString("rwInst_$cur", JSONObject().put("list", JSONArray().apply { rim.forEach { put(it.toJson()) } })
                .put("scan", st).put("scanN", sn).put("upd", ut).put("updN", un).toString())
        }
        val list = other + next
        e.putString("list", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString())
        e.putString("activeTree_$g", target.active)
        e.putString("outputTree_$g", target.out ?: target.mods)
        if (cur.isNotEmpty()) {
            e.putLong("lastScan_$g", data.optLong("scan")).putInt("lastScanN_$g", data.optInt("scanN"))
            e.putLong("lastUpd_$g", data.optLong("upd")).putInt("lastUpdN_$g", data.optInt("updN"))
        }
        e.remove("rwInst_$to").putString("rwInstances", instancesJson(l)).putString("rwInstance", to).apply()
        return list
    }

    var outputTreeUri: String?
        get() = prefs.getString("outputTree", null)
        set(v) = prefs.edit().putString("outputTree", v).apply()
}
