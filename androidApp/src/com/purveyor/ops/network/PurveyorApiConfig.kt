package com.purveyor.ops.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Centralized API endpoint and HTTP client configuration for the Purveyor Field Operations
 * Android app, targeting the live test server at https://backend.devartist.art.
 */
object PurveyorApiConfig {
    const val LIVE_BACKEND_BASE_URL = "https://backend.devartist.art"
    const val LIVE_DASHBOARD_BASE_URL = "https://dashboard.devartist.art"
    const val DEFAULT_BASE_URL = LIVE_BACKEND_BASE_URL
    const val USER_AGENT = "PurveyorOps-Android/1.0"

    /**
     * Builds an [OkHttpClient] with standard timeouts, WebSocket keepalive ping, and a consistent
     * User-Agent header so requests and WebSockets to Cloudflare-proxied backend.devartist.art
     * stay connected reliably.
     */
    fun createHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val original = chain.request()
            val builder = original.newBuilder()
                .header("User-Agent", USER_AGENT)
            if (original.header("Accept") == null) {
                builder.header("Accept", "application/json")
            }
            chain.proceed(builder.build())
        }
        .build()
}
