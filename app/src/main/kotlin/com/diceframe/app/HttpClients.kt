package com.diceframe.app

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp client instances (connection pooling + consistent User-Agent).
 *
 * - [defaultClient]: standard client with safe redirect following (APK downloads, manifests).
 * - [noRedirectClient]: refuses redirects automatically so pairing codes & bearer tokens
 *   are never forwarded across origins.
 */
object HttpClients {

    val userAgent: String
        get() = "DiceFrame-Android/${BuildConfig.VERSION_NAME}"

    val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                    .build()
                chain.proceed(req)
            }
            .build()
    }

    val noRedirectClient: OkHttpClient by lazy {
        defaultClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
