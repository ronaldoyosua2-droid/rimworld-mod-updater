package com.ronald.rimmodupdater

import android.content.Context
import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import `in`.dragonbra.javasteam.depotdownloader.data.PubFileItem
import `in`.dragonbra.javasteam.depotdownloader.data.UgcItem
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.enums.EWorkshopFileType
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesPublishedfileSteamclient
import `in`.dragonbra.javasteam.rpc.service.PublishedFile
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.authentication.AuthPollResult
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.EAuthSessionGuardType
import `in`.dragonbra.javasteam.steam.authentication.AuthenticationException
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.AnonymousLogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.concurrent.thread

/** Login Steam + download mod Workshop memakai JavaSteam. */
object SteamManager {

    class LoginRequired : Exception(tr("Perlu login Steam", "Steam login required"))

    /** App ID game yang sedang aktif (RimWorld 294100 / Project Zomboid 108600). */
    @Volatile var appId: Int = Game.RIMWORLD.appId

    /** Mod sebesar ini atau lebih di-download dengan jalur paralel lebih sedikit (hemat memori). */
    private const val BIG_MOD_BYTES = 50L * 1024 * 1024
    /** Jumlah download isi mod yang sedang berjalan (untuk penangan memori habis di AppLog). */
    val downloadsActive = java.util.concurrent.atomic.AtomicInteger(0)
    /** Diset AppLog kalau jalur download (OkHttp) kehabisan memori: download diulang lebih pelan, bukan crash. */
    @Volatile var oomDuringDownload = false

    private var client: SteamClient? = null
    private var manager: CallbackManager? = null
    private var user: SteamUser? = null
    @Volatile private var loopRunning = false

    @Volatile var loggedIn = false
        private set
    @Volatile var accountName: String? = null
    /** true = sesi anonymous (tanpa akun). */
    @Volatile var anonymous = false
        private set
    private var licenses: List<License> = emptyList()

    private var connectedSignal: CompletableDeferred<Unit>? = null
    private var logonSignal: CompletableDeferred<EResult>? = null
    private var licenseSignal: CompletableDeferred<List<License>>? = null

    /**
     * Android punya provider kriptografi bawaan bernama "BC" yang sudah dipangkas (tanpa SHA-1, dll.).
     * JavaSteam memakai provider bernama "BC", jadi ganti dengan BouncyCastle lengkap yang ikut di aplikasi.
     * Harus dipanggil sebelum JavaSteam dipakai.
     */
    fun installCrypto() {
        try {
            java.security.Security.removeProvider("BC")
            java.security.Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
            val ok = try {
                java.security.MessageDigest.getInstance("SHA-1", "BC"); true
            } catch (_: Exception) {
                false
            }
            AppLog.i("Kriptografi BouncyCastle lengkap dipasang (SHA-1: ${if (ok) "OK" else "TIDAK ADA"})")
        } catch (e: Throwable) {
            AppLog.e("Gagal memasang BouncyCastle", e)
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("steam", Context.MODE_PRIVATE)

    fun savedAccount(ctx: Context): String? = prefs(ctx).getString("account", null)

    /**
     * Klien HTTP sendiri untuk download dari CDN Steam:
     * - banyak koneksi disimpan siap pakai (bawaan cuma 5, padahal server CDN ~21) supaya tidak jabat tangan HTTPS terus,
     * - executor yang tidak bisa dimatikan, karena JavaSteam mematikan executor klien bersama saat sesi download ditutup.
     */
    private fun fastConfig(): `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration {
        val pool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "steam-http").apply { isDaemon = true } }
        val neverShutdown = object : java.util.concurrent.AbstractExecutorService() {
            override fun execute(command: Runnable) = pool.execute(command)
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: java.util.concurrent.TimeUnit) = false
        }
        val dispatcher = okhttp3.Dispatcher(neverShutdown).apply {
            maxRequests = 96
            maxRequestsPerHost = 8
        }
        val http = okhttp3.OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(64, 5, java.util.concurrent.TimeUnit.MINUTES))
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        return `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration.create { b ->
            b.withHttpClient(http)
        }
    }

    private fun ensureClient() {
        if (client != null) return
        val c = SteamClient(fastConfig())
        val m = CallbackManager(c)
        user = c.getHandler(SteamUser::class.java)

        m.subscribe(ConnectedCallback::class.java) { connectedSignal?.complete(Unit) }
        m.subscribe(DisconnectedCallback::class.java) {
            loggedIn = false
            AppLog.w("Terputus dari Steam")
            val err = Exception(tr("Koneksi ke Steam terputus", "Connection to Steam lost"))
            connectedSignal?.completeExceptionally(err)
            logonSignal?.completeExceptionally(err)
            licenseSignal?.completeExceptionally(err)
        }
        m.subscribe(LoggedOnCallback::class.java) { cb -> logonSignal?.complete(cb.result) }
        m.subscribe(LoggedOffCallback::class.java) { loggedIn = false }
        m.subscribe(LicenseListCallback::class.java) { cb ->
            if (cb.result == EResult.OK) {
                licenses = cb.licenseList
                licenseSignal?.complete(cb.licenseList)
            }
        }

        client = c
        manager = m
        loopRunning = true
        thread(name = "steam-callbacks", isDaemon = true) {
            while (loopRunning) {
                try {
                    manager?.runWaitCallbacks(1000L)
                } catch (_: Exception) {
                }
            }
        }
    }

    private suspend fun connect() {
        ensureClient()
        val c = client!!
        if (c.isConnected) return
        val sig = CompletableDeferred<Unit>()
        connectedSignal = sig
        AppLog.i("Menghubungkan ke Steam…")
        c.connect()
        withTimeout(30_000) { sig.await() }
    }

    private suspend fun logOn(account: String, refreshToken: String): EResult {
        val logon = CompletableDeferred<EResult>()
        val lic = CompletableDeferred<List<License>>()
        logonSignal = logon
        licenseSignal = lic
        user!!.logOn(LogOnDetails().apply {
            username = account
            accessToken = refreshToken
            shouldRememberPassword = true
            loginID = 0x52444D55 // nilai unik supaya tidak bentrok dengan sesi Steam lain
        })
        val result = withTimeout(30_000) { logon.await() }
        AppLog.i("Logon Steam ($account): $result")
        if (result == EResult.OK) {
            withTimeout(30_000) { lic.await() }
            loggedIn = true
            accountName = account
        }
        return result
    }

    /** Login anonymous (seperti SteamCMD "login anonymous"): tanpa akun, cukup ID mod. */
    private suspend fun logOnAnonymous(): EResult {
        val logon = CompletableDeferred<EResult>()
        val lic = CompletableDeferred<List<License>>()
        logonSignal = logon
        licenseSignal = lic
        user!!.logOnAnonymous(AnonymousLogOnDetails())
        val result = withTimeout(30_000) { logon.await() }
        AppLog.i("Logon Steam anonymous: $result")
        if (result == EResult.OK) {
            // daftar lisensi anonymous kadang tidak dikirim; jangan menunggu lama
            try { withTimeout(6_000) { lic.await() } } catch (_: Exception) {}
            loggedIn = true
            anonymous = true
            accountName = null
        }
        return result
    }

    /**
     * Pastikan tersambung: pakai akun kalau ada token tersimpan, kalau tidak → anonymous.
     * [forceAccount] = true → wajib akun (dipakai kalau anonymous ditolak untuk mod tertentu).
     */
    suspend fun ensureLoggedIn(ctx: Context, forceAccount: Boolean = false) = withContext(Dispatchers.IO) {
        if (loggedIn && client?.isConnected == true && !(forceAccount && anonymous)) return@withContext
        val account = prefs(ctx).getString("account", null)
        val token = prefs(ctx).getString("token", null)
        if (account == null || token == null) {
            if (forceAccount) throw LoginRequired()
            connect()
            if (logOnAnonymous() != EResult.OK) throw LoginRequired()
            return@withContext
        }
        if (anonymous) dropSession()
        connect()
        val result = logOn(account, token)
        if (result != EResult.OK) {
            prefs(ctx).edit().remove("token").apply()
            throw LoginRequired()
        }
    }

    /** Pertanyaan ke pengguna selama login (dijawab lewat dialog di layar). */
    interface LoginUi {
        /** true = setujui di aplikasi Steam, false = masukkan kode. */
        suspend fun chooseApproveInApp(): Boolean
        /** Ditampilkan sementara pengguna menyetujui di aplikasi Steam. true = sudah disetujui, false = batal. */
        suspend fun waitApproved(): Boolean
        /** Minta kode Steam Guard / email. null = batal. */
        suspend fun askCode(isEmail: Boolean, hint: String?, previousWrong: Boolean): String?
    }

    class LoginCancelled : Exception(tr("Login dibatalkan", "Login cancelled"))

    /** Jalankan [block]; kalau gagal karena koneksi putus, sambung ulang lalu coba lagi. */
    private suspend fun <T> withReconnect(what: String, block: suspend () -> T): T {
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                if (client?.isConnected != true) connect()
                return block()
            } catch (e: AuthenticationException) {
                throw e
            } catch (e: Exception) {
                last = e
                AppLog.w("$what gagal (percobaan ${attempt + 1}): ${e.javaClass.simpleName} ${e.message ?: ""}")
                delay(1500)
            }
        }
        throw last ?: Exception(tr("$what gagal", "$what failed"))
    }

    /**
     * Login pertama kali pakai username + password.
     * Tahan terhadap koneksi yang putus saat aplikasi ditinggal ke aplikasi Steam untuk menyetujui login.
     */
    suspend fun loginWithPassword(ctx: Context, username: String, password: String, ui: LoginUi) =
        withContext(Dispatchers.IO) {
            if (anonymous) dropSession() // ganti dari sesi anonymous ke akun
            connect()
            val details = AuthSessionDetails().apply {
                this.username = username
                this.password = password
                persistentSession = true
                deviceFriendlyName = "ModSync Update (Android)"
                authenticator = null // verifikasi ditangani sendiri di bawah
            }
            val session = withReconnect("Mulai login") {
                client!!.authentication.beginAuthSessionViaCredentials(details).await()
            }
            val confirmations = session.allowedConfirmations
            val types = confirmations.map { it.confirmationType }
            AppLog.i("Jenis verifikasi Steam: $types, interval ${session.pollingInterval}s")

            if (!types.contains(EAuthSessionGuardType.k_EAuthSessionGuardType_None)) {
                val canApprove = types.contains(EAuthSessionGuardType.k_EAuthSessionGuardType_DeviceConfirmation)
                val codeConf = confirmations.firstOrNull {
                    it.confirmationType == EAuthSessionGuardType.k_EAuthSessionGuardType_DeviceCode ||
                        it.confirmationType == EAuthSessionGuardType.k_EAuthSessionGuardType_EmailCode
                }
                val approve = when {
                    canApprove && codeConf != null -> ui.chooseApproveInApp()
                    canApprove -> true
                    else -> false
                }
                if (approve) {
                    AppLog.i("Menunggu persetujuan di aplikasi Steam")
                    if (!ui.waitApproved()) throw LoginCancelled()
                } else if (codeConf != null) {
                    val isEmail = codeConf.confirmationType == EAuthSessionGuardType.k_EAuthSessionGuardType_EmailCode
                    var wrong = false
                    while (true) {
                        val code = ui.askCode(isEmail, codeConf.associatedMessage, wrong) ?: throw LoginCancelled()
                        try {
                            withReconnect("Kirim kode") {
                                session.sendSteamGuardCode(code, codeConf.confirmationType).await()
                            }
                            AppLog.i("Kode Steam Guard diterima")
                            break
                        } catch (e: AuthenticationException) {
                            AppLog.w("Kode ditolak: ${e.result}")
                            if (e.result == EResult.InvalidLoginAuthCode || e.result == EResult.TwoFactorCodeMismatch) {
                                wrong = true
                            } else {
                                throw e
                            }
                        }
                    }
                } else {
                    throw Exception(tr("Jenis verifikasi Steam belum didukung: $types", "Unsupported Steam verification type: $types"))
                }
            }

            // Cek status persetujuan tiap beberapa detik, sambung ulang kalau koneksi putus.
            val interval = (session.pollingInterval * 1000).toLong().coerceIn(2000L, 10_000L)
            val deadline = System.currentTimeMillis() + 180_000
            var poll: AuthPollResult? = null
            while (poll == null) {
                if (System.currentTimeMillis() > deadline) {
                    throw Exception(tr("Persetujuan login tidak diterima dalam 3 menit. Coba lagi.", "Login approval not received within 3 minutes. Try again."))
                }
                try {
                    if (client?.isConnected != true) connect()
                    poll = session.pollAuthSessionStatus().await()
                } catch (e: AuthenticationException) {
                    if (e.result == EResult.Expired || e.result == EResult.FileNotFound) {
                        throw Exception(tr("Permintaan login sudah kedaluwarsa. Coba login lagi.", "The login request expired. Try logging in again."))
                    }
                    AppLog.w("Cek status login: ${e.message}")
                } catch (e: Exception) {
                    AppLog.w("Cek status login gagal (${e.javaClass.simpleName}), sambung ulang…")
                }
                if (poll == null) delay(interval)
            }
            val auth = poll!!
            AppLog.i("Persetujuan login diterima untuk ${auth.accountName}")

            val result = withReconnect("Logon") { logOn(auth.accountName, auth.refreshToken) }
            if (result != EResult.OK) throw Exception(tr("Login Steam gagal: $result", "Steam login failed: $result"))
            prefs(ctx).edit()
                .putString("account", auth.accountName)
                .putString("token", auth.refreshToken)
                .apply()
        }

    /** Putuskan sesi sekarang (dipakai saat pindah anonymous → akun). */
    private fun dropSession() {
        try { user?.logOff() } catch (_: Exception) {}
        try { client?.disconnect() } catch (_: Exception) {}
        loggedIn = false
        anonymous = false
        accountName = null
        licenses = emptyList()
    }

    fun logout(ctx: Context) {
        anonymous = false
        prefs(ctx).edit().clear().apply()
        try {
            user?.logOff()
        } catch (_: Exception) {
        }
        loggedIn = false
        accountName = null
    }

    /** Download 1 mod Workshop ke [dir] (folder kosong di penyimpanan internal aplikasi). */
    suspend fun downloadMod(
        ctx: Context,
        workshopId: Long,
        dir: File,
        onStatus: (String) -> Unit,
        onFraction: (Float) -> Unit = {},
        onChunk: (Long) -> Unit = {},
        onFile: (String) -> Unit = {},
        onlyFiles: Set<String>? = null,
    ): Boolean {
        val partial = runDepot(
            ctx, workshopId, dir, manifestOnly = false, onStatus = onStatus, onFraction = onFraction,
            onChunk = onChunk, onFile = onFile, onlyFiles = onlyFiles,
        )
        val count = ModFiles.downloadedFiles(dir).size
        AppLog.i("Download $workshopId selesai: $count file")
        if (count == 0) {
            throw Exception(tr("Download selesai tapi tidak ada file. Mungkin akunmu tidak punya game-nya, atau mod-nya dihapus.", "Download finished but no files arrived. Your account may not own the game, or the mod was removed."))
        }
        return partial
    }

    /**
     * Aktifkan fitur "hanya file tertentu" di DepotDownloader (ada di library tapi tidak bisa diatur dari luar).
     * true = berhasil, false = tetap download semua file.
     */
    private fun restrictFiles(dd: DepotDownloader, files: Set<String>): Boolean = try {
        val cfgField = DepotDownloader::class.java.getDeclaredField("config").apply { isAccessible = true }
        val cfg = cfgField.get(dd)!!
        val cls = cfg.javaClass
        cls.getDeclaredField("usingFileList").apply { isAccessible = true }.setBoolean(cfg, true)
        @Suppress("UNCHECKED_CAST")
        val set = cls.getDeclaredField("filesToDownload").apply { isAccessible = true }.get(cfg) as java.util.HashSet<String>
        set.clear()
        set.addAll(files)
        val ok = cls.getDeclaredField("usingFileList").apply { isAccessible = true }.getBoolean(cfg)
        AppLog.i("Mode file tertentu: ${if (ok) "aktif" else "GAGAL"} (${files.size} file)")
        ok
    } catch (e: Throwable) {
        AppLog.e("Mode file tertentu gagal diaktifkan, download semua file", e)
        false
    }

    /** Ambil daftar file resmi (manifest) sebuah mod tanpa men-download isinya. */
    suspend fun fetchManifest(ctx: Context, workshopId: Long, dir: File, onStatus: (String) -> Unit): List<ModFiles.RemoteFile> {
        runDepot(ctx, workshopId, dir, manifestOnly = true, onStatus = onStatus)
        val txt = dir.listFiles()?.firstOrNull { it.name.startsWith("manifest_") && it.name.endsWith(".txt") }
            ?: throw Exception(tr("Daftar file mod tidak didapat dari Steam", "Mod file list not received from Steam"))
        return ModFiles.parseManifest(txt)
    }

    /**
     * Tambalan bug JavaSteam 1.8.0: mod Workshop biasa bertipe 0 ("Community"), tapi library
     * membacanya sebagai "First" (nama lain untuk 0) yang tidak ada di daftar tipe yang didukung,
     * sehingga semua mod RimWorld dilewati. Tambahkan "First" ke daftar itu.
     */
    private val workshopTypePatched: Boolean by lazy {
        try {
            val candidates = listOf(DepotDownloader::class.java) +
                DepotDownloader::class.java.declaredClasses.toList()
            val field = candidates.flatMap { it.declaredFields.toList() }.firstOrNull {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    Set::class.java.isAssignableFrom(it.type) &&
                    it.name.contains("Workshop", ignoreCase = true)
            } ?: throw Exception("field tidak ditemukan")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val set = field.get(null) as MutableSet<EWorkshopFileType>
            set.add(EWorkshopFileType.First)
            AppLog.i("Tambalan tipe mod Workshop aktif (${field.name}: $set)")
            true
        } catch (e: Throwable) {
            AppLog.e("Tambalan tipe mod Workshop gagal", e)
            false
        }
    }

    /**
     * Ambil daftar file resmi untuk banyak mod sekaligus, memakai SATU sesi download
     * (info game, kunci akses dan server cukup diminta sekali).
     */
    suspend fun fetchManifests(
        ctx: Context,
        ids: List<Long>,
        baseDir: File,
        onStatus: (String) -> Unit,
        onFraction: (Float) -> Unit = {},
        onManifest: (Long, Result<List<ModFiles.RemoteFile>>) -> Unit = { _, _ -> },
    ): Map<Long, Result<List<ModFiles.RemoteFile>>> = withContext(Dispatchers.IO) {
        if (!loggedIn || client?.isConnected != true) ensureLoggedIn(ctx)
        val all = ids.distinct()
        val started = System.currentTimeMillis()
        val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
        val report: () -> Unit = {
            onStatus(tr("Ambil daftar file dari Steam: ${doneCount.get()}/${all.size} mod", "Getting file lists from Steam: ${doneCount.get()}/${all.size} mods"))
            onFraction(doneCount.get().toFloat() / all.size.coerceAtLeast(1))
        }
        report()
        // Bagi ke beberapa jalur yang berjalan bersamaan (round-robin supaya mod besar tersebar).
        val lanes = minOf(4, all.size).coerceAtLeast(1)
        val groups = (0 until lanes).map { lane -> all.filterIndexed { i, _ -> i % lanes == lane } }
        val merged = kotlinx.coroutines.coroutineScope {
            groups.map { g ->
                async { fetchManifestsLane(g, baseDir, doneCount, report, onManifest) }
            }.awaitAll()
        }.fold(mutableMapOf<Long, Result<List<ModFiles.RemoteFile>>>()) { acc, m -> acc.putAll(m); acc }
        AppLog.i("Ambil ${all.size} daftar file ($lanes jalur) selesai dalam ${(System.currentTimeMillis() - started) / 1000} detik")
        merged
    }

    private suspend fun fetchManifestsLane(
        ids: List<Long>,
        baseDir: File,
        doneCount: java.util.concurrent.atomic.AtomicInteger,
        report: () -> Unit,
        onManifest: (Long, Result<List<ModFiles.RemoteFile>>) -> Unit,
    ): Map<Long, Result<List<ModFiles.RemoteFile>>> = withContext(Dispatchers.IO) {
        val c = client ?: throw LoginRequired()

        val order = ids.distinct()
        val dirs = order.associateWith { File(baseDir, it.toString()).apply { deleteRecursively(); mkdirs() } }
        val results = java.util.concurrent.ConcurrentHashMap<Long, Result<List<ModFiles.RemoteFile>>>()
        val activity = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())

        fun parse(id: Long): Result<List<ModFiles.RemoteFile>> = runCatching {
            val txt = dirs[id]!!.listFiles()?.firstOrNull { it.name.startsWith("manifest_") && it.name.endsWith(".txt") }
                ?: throw Exception(tr("Daftar file tidak didapat dari Steam", "File list not received from Steam"))
            ModFiles.parseManifest(txt)
        }

        workshopTypePatched
        val dd = DepotDownloader(
            steamClient = c,
            licenses = licenses,
            debug = false,
            useLanCache = false,
            maxDownloads = 4,
            maxDecompress = 2,
            maxFileWrites = 1,
        )
        dd.addListener(object : IDownloadListener {
            override fun onDownloadStarted(item: DownloadItem) {
                activity.set(System.currentTimeMillis())
                val id = (item as? PubFileItem)?.pubFile ?: return
                // Item sebelumnya yang selesai tanpa kabar dianggap gagal.
                for (prev in order.takeWhile { it != id }) {
                    if (!results.containsKey(prev)) parse(prev).let { r -> if (results.putIfAbsent(prev, r) == null) { doneCount.incrementAndGet(); report(); onManifest(prev, r) } }
                }
            }

            override fun onDownloadCompleted(item: DownloadItem) {
                activity.set(System.currentTimeMillis())
                val id = (item as? PubFileItem)?.pubFile ?: return
                parse(id).let { r -> if (results.putIfAbsent(id, r) == null) { doneCount.incrementAndGet(); report(); onManifest(id, r) } }
            }

            override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                activity.set(System.currentTimeMillis())
                val id = (item as? PubFileItem)?.pubFile ?: return
                AppLog.e("Gagal ambil daftar file $id", error)
                Result.failure<List<ModFiles.RemoteFile>>(error).let { r -> if (results.putIfAbsent(id, r) == null) { doneCount.incrementAndGet(); report(); onManifest(id, r) } }
            }

            override fun onStatusUpdate(message: String) {
                activity.set(System.currentTimeMillis())
            }
        })

        try {
            order.forEach { id ->
                dd.add(
                    PubFileItem(
                        appId = appId,
                        pubFile = id,
                        installToGameNameDirectory = false,
                        installDirectory = dirs[id]!!.absolutePath,
                        verify = false,
                        downloadManifestOnly = true,
                    )
                )
            }
            dd.finishAdding()
            while (results.size < order.size) {
                delay(200)
                if (System.currentTimeMillis() - activity.get() > 45_000) {
                    AppLog.w("Ambil daftar file: tidak ada kemajuan 45 detik, berhenti")
                    break
                }
            }
        } finally {
            try {
                dd.close()
            } catch (_: Exception) {
            }
        }
        order.associateWith { id -> results[id] ?: parse(id).takeIf { it.isSuccess } ?: Result.failure(Exception(tr("Steam tidak merespons", "Steam is not responding"))) }
    }

    private suspend fun runDepot(
        ctx: Context,
        workshopId: Long,
        dir: File,
        manifestOnly: Boolean,
        onStatus: (String) -> Unit,
        onFraction: (Float) -> Unit = {},
        onChunk: (Long) -> Unit = {},
        onFile: (String) -> Unit = {},
        onlyFiles: Set<String>? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        // Sambung ulang otomatis (pakai token tersimpan) kalau koneksi sempat putus.
        if (!loggedIn || client?.isConnected != true) ensureLoggedIn(ctx)
        val c = client ?: throw LoginRequired()

        // Download HANYA konten item ini (UGC = manifest-nya sendiri). Lewat PubFileItem, sebuah koleksi
        // ikut men-download semua isinya sekaligus → memori habis → crash (mis. "LFS Mods", 29 mod).
        var details = try { WorkshopApi.getDetails(listOf(workshopId.toString()))[workshopId.toString()] } catch (e: Exception) {
            AppLog.w("Detail $workshopId gagal dibaca (${e.message}), pakai cara lama"); null
        }
        // mod tidak publik (alpha / hidden): ambil detail lewat akun yang login
        if (details?.ok != true && loggedIn && !anonymous) {
            accountDetails(appId, listOf(workshopId.toString()))[workshopId.toString()]?.takeIf { it.ok }?.let {
                AppLog.i("Mod $workshopId tidak publik, download lewat akun")
                details = it
            }
        }
        val det = details
        if (det != null && det.ok && WorkshopApi.hasNoContent(det)) {
            throw CollectionException(workshopId)
        }
        // Anonymous: jalur UGC (lancar untuk mod publik). Akun: jalur Published File, karena jalur UGC
        // menanyakan RemoteStorage dulu dan permintaan itu bisa tidak dijawab (timeout 10 dtk) untuk mod hidden.
        // Koleksi sudah diblokir di atas, jadi Published File tidak akan men-download isi koleksi.
        val ugc = if (!anonymous) null else details?.contentId?.toULongOrNull()?.toLong()?.takeIf { it != 0L }
        AppLog.i("Download $workshopId lewat ${if (ugc != null) "UGC (anonymous)" else "Published File (${if (anonymous) "anonymous" else "akun"})"}")

        // Banyak permintaan paralel = cepat untuk mod kecil, tapi mod besar (musik, tekstur) punya potongan ~1 MB:
        // 48 potongan besar sekaligus menghabiskan memori (crash P-Music). Mod besar: 8 jalur, lalu 4 kalau tetap habis.
        val size = det?.fileSize ?: 0L
        val first = when {
            manifestOnly -> 48
            size >= BIG_MOD_BYTES -> 8
            size <= 0L -> 16
            else -> 48
        }
        val lanes = if (manifestOnly) listOf(first) else listOf(first, 4).distinct()
        if (!manifestOnly) AppLog.i("Download $workshopId: ${if (size > 0) "${size / (1024 * 1024)} MB" else "ukuran ?"}, $first jalur paralel")
        if (!manifestOnly) downloadsActive.incrementAndGet()
        try {
            lanes.forEachIndexed { attempt, maxDl ->
                oomDuringDownload = false
                try {
                    return@withContext runOnce(c, workshopId, dir, manifestOnly, ugc, maxDl, onlyFiles, onStatus, onFraction, onChunk, onFile)
                } catch (e: Throwable) {
                    val oom = oomDuringDownload || e is OutOfMemoryError || e.cause is OutOfMemoryError
                    if (!oom || attempt == lanes.lastIndex || e is kotlinx.coroutines.CancellationException) {
                        if (oom) throw Exception(tr("Memori HP tidak cukup untuk mod sebesar ini", "Not enough phone memory for a mod this big"), e)
                        throw e
                    }
                    AppLog.w("Memori hampir habis saat download $workshopId ($maxDl jalur): diulang dengan ${lanes[attempt + 1]} jalur")
                    onStatus(tr("Memori hampir habis, diulang lebih pelan…", "Memory almost full, retrying slower…"))
                    System.gc()
                    delay(1500)
                }
            }
            false
        } finally {
            if (!manifestOnly) downloadsActive.decrementAndGet()
            oomDuringDownload = false
        }
    }

    private suspend fun runOnce(
        c: SteamClient,
        workshopId: Long,
        dir: File,
        manifestOnly: Boolean,
        ugc: Long?,
        maxDl: Int,
        onlyFiles: Set<String>?,
        onStatus: (String) -> Unit,
        onFraction: (Float) -> Unit,
        onChunk: (Long) -> Unit,
        onFile: (String) -> Unit,
    ): Boolean {
        val done = CompletableDeferred<Unit>()
        val activity = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())

        workshopTypePatched
        val dd = DepotDownloader(
            steamClient = c,
            licenses = licenses,
            debug = true,
            useLanCache = false,
            maxDownloads = maxDl,
            maxDecompress = 4,
            maxFileWrites = 1,
        )
        dd.addListener(object : IDownloadListener {
            override fun onDownloadCompleted(item: DownloadItem) {
                done.complete(Unit)
            }

            override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                AppLog.e("DepotDownloader gagal untuk $workshopId", error)
                done.completeExceptionally(error)
            }

            override fun onStatusUpdate(message: String) {
                activity.set(System.currentTimeMillis())
                onStatus(message)
            }

            override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                activity.set(System.currentTimeMillis())
                onStatus(tr("Download: $fileName", "Download: $fileName"))
                onFraction(depotPercentComplete)
                onFile(fileName)
            }

            override fun onChunkCompleted(depotId: Int, depotPercentComplete: Float, compressedBytes: Long, uncompressedBytes: Long) {
                activity.set(System.currentTimeMillis())
                onFraction(depotPercentComplete)
                onChunk(uncompressedBytes)
            }
        })
        dd.getCompletion().whenComplete { _, err ->
            if (err != null) done.completeExceptionally(err) else done.complete(Unit)
        }

        val partial = onlyFiles != null && restrictFiles(dd, onlyFiles)

        try {
            dd.add(
                if (ugc != null) UgcItem(
                    appId = appId,
                    ugcId = ugc,
                    installToGameNameDirectory = false,
                    installDirectory = dir.absolutePath,
                    verify = false,
                    downloadManifestOnly = manifestOnly,
                ) else PubFileItem(
                    appId = appId,
                    pubFile = workshopId,
                    installToGameNameDirectory = false,
                    installDirectory = dir.absolutePath,
                    verify = false,
                    downloadManifestOnly = manifestOnly,
                )
            )
            dd.finishAdding()
            // Tunggu selesai, tapi gagal kalau terlalu lama tidak ada kemajuan.
            val limit = if (manifestOnly) 90_000L else 180_000L
            while (!done.isCompleted) {
                delay(300)
                if (oomDuringDownload) throw OutOfMemoryError("memori habis di jalur download")
                if (System.currentTimeMillis() - activity.get() > limit) {
                    throw Exception(tr("Steam tidak merespons (macet ${limit / 1000} detik)", "Steam is not responding (stalled ${limit / 1000} s)"))
                }
            }
            done.await()
            if (oomDuringDownload) throw OutOfMemoryError("memori habis di jalur download")
        } finally {
            try {
                dd.close()
            } catch (_: Exception) {
            }
        }
        return partial
    }

    /** Item Workshop tanpa konten sendiri: koleksi / paket berisi mod lain. Tidak di-download langsung. */
    class CollectionException(val id: Long) : Exception(
        tr("Ini koleksi/paket berisi mod lain, bukan mod. Pasang lewat [+] INSTALL supaya isinya dipasang satu per satu.",
            "This is a collection/pack of other mods, not a mod. Install it via [+] INSTALL so its mods are installed one by one."))

    /**
     * Detail mod lewat AKUN yang login (bukan Web API publik): mod hidden/alpha yang boleh diakses
     * akun ini ikut terbaca. Hanya untuk sesi akun; anonymous → kosong.
     */
    suspend fun accountDetails(appId: Int, ids: List<String>): Map<String, WorkshopApi.Details> = withContext(Dispatchers.IO) {
        val c = client
        if (ids.isEmpty() || c == null || !loggedIn || anonymous || !c.isConnected) return@withContext emptyMap()
        val out = mutableMapOf<String, WorkshopApi.Details>()
        try {
            val unified = c.getHandler(SteamUnifiedMessages::class.java) ?: return@withContext emptyMap()
            val service = unified.createService(PublishedFile::class.java)
            ids.mapNotNull { it.toLongOrNull() }.chunked(50).forEach { chunk ->
                val req = SteammessagesPublishedfileSteamclient.CPublishedFile_GetDetails_Request.newBuilder().apply {
                    appid = appId
                    includechildren = false
                    chunk.forEach { addPublishedfileids(it) }
                }.build()
                val res = withTimeout(30_000) { service.getDetails(req).await() }
                if (res.result != EResult.OK) {
                    AppLog.w("GetDetails (akun) ditolak: ${res.result}")
                    return@forEach
                }
                res.body.publishedfiledetailsList.forEach { d ->
                    val id = d.publishedfileid.toString()
                    val ok = d.result == EResult.OK.code() && d.hcontentFile != 0L
                    AppLog.i("Akun: mod $id result=${d.result} visibility=${d.visibility} banned=${d.banned} content=${d.hcontentFile != 0L}")
                    out[id] = WorkshopApi.Details(
                        id = id,
                        ok = ok,
                        title = d.title.ifBlank { null },
                        timeUpdated = d.timeUpdated.toLong(),
                        fileSize = d.fileSize,
                        appId = d.consumerAppid,
                        contentId = if (d.hcontentFile != 0L) java.lang.Long.toUnsignedString(d.hcontentFile) else "",
                    )
                }
            }
        } catch (e: Exception) {
            AppLog.w("GetDetails lewat akun gagal: ${e.message}")
        }
        out
    }

    /**
     * Mod yang di-subscribe akun yang login untuk game [appId] (hanya dibaca). Steam memberikannya hanya ke akunnya sendiri,
     * jadi sesi anonymous → [LoginRequired].
     */
    suspend fun subscribed(ctx: Context, appId: Int): List<WorkshopApi.Details> = withContext(Dispatchers.IO) {
        ensureLoggedIn(ctx, forceAccount = true)
        val c = client ?: throw LoginRequired()
        val me = c.steamID?.convertToUInt64() ?: throw LoginRequired()
        val service = (c.getHandler(SteamUnifiedMessages::class.java) ?: throw Exception("SteamUnifiedMessages")).createService(PublishedFile::class.java)
        val out = LinkedHashMap<String, WorkshopApi.Details>()
        var page = 1
        while (page <= 50) {
            val req = SteammessagesPublishedfileSteamclient.CPublishedFile_GetUserFiles_Request.newBuilder().apply {
                steamid = me
                appid = appId
                this.page = page
                numperpage = 100
                type = "mysubscriptions"
            }.build()
            val res = withTimeout(30_000) { service.getUserFiles(req).await() }
            if (res.result != EResult.OK) throw Exception(tr("Steam menolak daftar subscribe (${res.result})", "Steam refused the subscription list (${res.result})"))
            val list = res.body.publishedfiledetailsList
            AppLog.i("Subscribe app $appId halaman $page: ${list.size} dari ${res.body.total}")
            val before = out.size
            list.forEach { d ->
                val id = java.lang.Long.toUnsignedString(d.publishedfileid)
                if (d.consumerAppid != 0 && d.consumerAppid != appId) return@forEach
                out[id] = WorkshopApi.Details(
                    id = id,
                    ok = d.hcontentFile != 0L,
                    title = d.title.ifBlank { null },
                    timeUpdated = d.timeUpdated.toLong(),
                    fileSize = d.fileSize,
                    appId = d.consumerAppid,
                    contentId = if (d.hcontentFile != 0L) java.lang.Long.toUnsignedString(d.hcontentFile) else "",
                    previewUrl = d.previewUrl.ifBlank { null },
                )
            }
            // halaman terakhir, atau Steam mengulang halaman yang sama
            if (list.isEmpty() || out.size == before || page * 100 >= res.body.total) break
            page++
        }
        out.values.toList()
    }
}
