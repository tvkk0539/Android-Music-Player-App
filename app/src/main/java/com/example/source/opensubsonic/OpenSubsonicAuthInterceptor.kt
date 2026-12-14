package com.example.source.opensubsonic

import com.example.data.prefs.PureBitPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Dynamic OkHttp interceptor that transparently signs outgoing OpenSubsonic `/rest/<endpoint>`
 * requests (Media3 raw streams, offline downloads, and Coil cover art) using cached
 * credentials from [PureBitPreferences].
 *
 * Keeps `purebit_library.db` and `purebit_vault.db` 100% free of passwords, tokens, or API keys.
 */
class OpenSubsonicAuthInterceptor(
    private val preferences: PureBitPreferences
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val url = original.url

        if (OpenSubsonicAuthSigner.hasAuthParams(url)) {
            return chain.proceed(original)
        }

        if (!preferences.isAuthCacheLoaded) {
            runCatching { runBlocking { preferences.preloadAuthCache() } }
        }

        val credentials = preferences.getCachedOpenSubsonicCredentialsForUrl(url)
            ?: return chain.proceed(original)

        val signedUrl = OpenSubsonicAuthSigner.signUrl(url, credentials)
        return chain.proceed(original.newBuilder().url(signedUrl).build())
    }
}
