package org.imdtv.iptvtv

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.imdtv.iptvtv.data.db.login

class IptvApp : Application(), coil.ImageLoaderFactory {
    private val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(org.imdtv.iptvtv.ui.AppLanguage.wrap(base))

    override fun onCreate() {
        super.onCreate()
        org.imdtv.iptvtv.ui.AppLanguage.refresh(this)
        container = AppContainer(this)
        container.providerRepository.removeLogoPack = { id -> container.logoPack.remove(id) }
        startup.launch { container.updater.cleanupInstalledApk() }
        container.startMetadataPrefetch()
        startup.launch {
            org.imdtv.iptvtv.player.VodPlaybackWork.active.collect { active ->
                if (active) coil.Coil.imageLoader(this@IptvApp).memoryCache?.clear()
            }
        }
        // Recovery must not wait for metadata, sync or login migration.
        startup.launch {
            runCatching { container.recordingScheduler.rearm { container.recordings.running.value.keys } }
                .onFailure { android.util.Log.e("IptvApp", "Setting recording alarms failed", it) }
        }
        // Once per old playlist: encrypt its login and take it out of saved links (no-op afterwards).
        startup.launch {
            org.imdtv.iptvtv.data.support.LogCollector.start(this@IptvApp)
            container.sync.start()
            container.search // created here, not lazily on the main thread (it registers a Room observer)
            runCatching { container.providerRepository.sealOldRows() }.onFailure { android.util.Log.e("IptvApp", "Sealing logins failed", it) }

        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        org.imdtv.iptvtv.ui.AppLanguage.refresh(this)
    }

    /** Android emulators/Robolectric terminate an Application before resetting SQLite. Join our jobs
     * first so a recording/provider observer cannot query a connection belonging to the previous app.
     * Physical Android processes are killed without this callback.
     */
    override fun onTerminate() {
        runBlocking {
            startup.coroutineContext[Job]?.cancelAndJoin()
            if (::container.isInitialized) container.background.coroutineContext[Job]?.cancelAndJoin()
        }
        super.onTerminate()
    }

    /** SVG badges (OpenLigaDB), plus Plex image links with their saved server token. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this).components { add(coil.decode.SvgDecoder.Factory()) }.okHttpClient {
        okhttp3.OkHttpClient.Builder().addInterceptor(org.imdtv.iptvtv.data.metadata.WikimediaUserAgent("AstraGlass2/" + BuildConfig.VERSION_NAME)).addInterceptor { chain ->
            var r = chain.request()
            if (r.header("User-Agent") == null) {
                val host = r.url.host
                val agent = runBlocking(Dispatchers.IO) {
                    container.db.providerDao().all().firstOrNull {
                        it.url.toHttpUrlOrNull()?.host == host && !it.userAgent.isNullOrBlank()
                    }?.userAgent
                }
                if (agent != null) r = r.newBuilder().header("User-Agent", agent).build()
            }
            if (r.url.queryParameter("X-Plex-Token") != org.imdtv.iptvtv.data.security.PASS_TOKEN) return@addInterceptor chain.proceed(r)
            val login = plexLogins(r.url.host)
            chain.proceed(r.newBuilder().url(org.imdtv.iptvtv.data.security.withLogin(r.url.toString(), login)).build())
        }.build()
    }.memoryCache {
        val activityManager = getSystemService(android.app.ActivityManager::class.java)
        val mib = 1024L * 1024
        val budgetBase = minOf(activityManager.memoryClass.toLong() * mib, Runtime.getRuntime().maxMemory())
        val budget = when {
            activityManager.isLowRamDevice || budgetBase <= 160 * mib ->
                (budgetBase * 6 / 100).coerceIn(6 * mib, 10 * mib)
            budgetBase <= 256 * mib ->
                (budgetBase * 8 / 100).coerceIn(12 * mib, 20 * mib)
            else -> (budgetBase / 10).coerceAtMost(40 * mib)
        }
        coil.memory.MemoryCache.Builder(this).maxSizeBytes(budget.toInt()).build()
    }.diskCache {
        coil.disk.DiskCache.Builder().directory(cacheDir.resolve("image_cache"))
            .maxSizeBytes(32L * 1024 * 1024).build()
    }.build()

    @Volatile private var plexByHost: Map<String, org.imdtv.iptvtv.data.security.Login> = emptyMap()
    /** On Coil's IO thread; re-reads the Plex playlists when a host is new (a server just added). */
    private fun plexLogins(host: String) = plexByHost[host] ?: kotlinx.coroutines.runBlocking {
        container.db.providerDao().all().filter { it.type == org.imdtv.iptvtv.data.db.ProviderType.PLEX }
            .mapNotNull { p -> p.login()?.let { (p.url.toHttpUrlOrNull()?.host ?: return@mapNotNull null) to it } }.toMap()
    }.also { plexByHost = it }[host]
}
