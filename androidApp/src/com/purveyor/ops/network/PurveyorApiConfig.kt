package com.purveyor.ops.network

/**
 * Centralized API endpoint configuration for the Purveyor Field Operations Android app.
 * Defaults to the live test server at https://backend.devartist.art (paired with
 * https://dashboard.devartist.art).
 */
object PurveyorApiConfig {
    const val LIVE_BACKEND_BASE_URL = "https://backend.devartist.art"
    const val LIVE_DASHBOARD_BASE_URL = "https://dashboard.devartist.art"
    const val DEFAULT_BASE_URL = LIVE_BACKEND_BASE_URL
}
