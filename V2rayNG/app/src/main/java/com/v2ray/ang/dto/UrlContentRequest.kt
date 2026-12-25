package com.v2ray.ang.dto

data class UrlContentRequest(
    val url: String?,
    val timeout: Int = 15000,
    /** Limit for the whole request in milliseconds; 0 means none. */
    val totalTimeout: Int = 0,
    /** Limit until the server starts to answer, over all of its addresses; 0 means none. */
    val answerTimeout: Int = 0,
    val httpPort: Int = 0,
    val proxyUsername: String? = null,
    val proxyPassword: String? = null,
    val userAgent: String? = null,
    val requestHeaders: String? = null
)