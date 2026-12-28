package org.mindcraftce.mindcraftUnleashed.core

import java.net.http.HttpClient
import java.time.Duration

/**
 * Shared lazy {@link HttpClient} pool so LLM roles, decision clients, OAuth,
 * voice, uploaders, and web tools do not each spin up their own selector
 * thread, worker pool, and SSL context.
 */
internal object SharedHttp {
    val default: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }

    val followingRedirects: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
    }
}
