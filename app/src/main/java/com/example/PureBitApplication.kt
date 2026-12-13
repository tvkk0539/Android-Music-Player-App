package com.example

import android.app.Application
import com.example.audio.PlaybackController
import com.example.audio.UsbDacAudioController
import com.example.data.local.PureBitDatabase
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.download.DownloadManagerController
import com.example.source.DirectUrlImporter
import com.example.source.LocalFolderScanner
import com.example.source.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class PureBitApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: PureBitDatabase
        private set
    lateinit var preferences: PureBitPreferences
        private set
    lateinit var repository: PureBitRepository
        private set
    lateinit var okHttpClient: OkHttpClient
        private set
    lateinit var usbDacAudioController: UsbDacAudioController
        private set
    lateinit var playbackController: PlaybackController
        private set
    lateinit var localFolderScanner: LocalFolderScanner
        private set
    lateinit var webDavClient: WebDavClient
        private set
    lateinit var directUrlImporter: DirectUrlImporter
        private set
    lateinit var downloadManagerController: DownloadManagerController
        private set

    override fun onCreate() {
        super.onCreate()

        database = PureBitDatabase.getInstance(this)
        preferences = PureBitPreferences(this)
        repository = PureBitRepository(database, preferences)

        // Preload WebDAV auth header cache asynchronously for synchronous OkHttp interceptor access
        appScope.launch { preferences.preloadAuthCache() }

        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                if (original.header("Authorization") != null) {
                    chain.proceed(original)
                } else {
                    val auth = preferences.getCachedAuthHeaderForUrl(original.url.toString())
                    if (!auth.isNullOrBlank()) {
                        chain.proceed(original.newBuilder().header("Authorization", auth).build())
                    } else {
                        chain.proceed(original)
                    }
                }
            }
            .build()

        usbDacAudioController = UsbDacAudioController(this)
        playbackController = PlaybackController(this, repository, usbDacAudioController)
        localFolderScanner = LocalFolderScanner(this, repository)
        webDavClient = WebDavClient(okHttpClient, repository)
        directUrlImporter = DirectUrlImporter(okHttpClient, webDavClient, repository)
        downloadManagerController = DownloadManagerController(this, repository)
    }
}
