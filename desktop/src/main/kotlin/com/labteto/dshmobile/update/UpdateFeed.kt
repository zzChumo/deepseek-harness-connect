package com.labteto.dshmobile.update

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which URLs the desktop update checker is willing to fetch or hand to a browser.
 */
fun interface DownloadHostPolicy {
    fun allows(url: HttpUrl): Boolean

    companion object {
        val GITHUB_HOSTS: Set<String> = setOf(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
        )

        val GitHub = DownloadHostPolicy { url ->
            url.isHttps && url.port == 443 && url.host in GITHUB_HOSTS &&
                url.username.isEmpty() && url.password.isEmpty()
        }
    }
}

/** [DownloadHostPolicy.allows] for a URL that may not parse; anything unparseable is refused. */
fun DownloadHostPolicy.allowsUrl(url: String): Boolean = url.toHttpUrlOrNull()?.let(::allows) ?: false

/** Where the desktop app asks for the latest release, and which hosts it trusts. */
data class UpdateFeed(
    val latestReleaseUrl: String,
    val releasesPageUrl: String,
    val policy: DownloadHostPolicy,
) {
    companion object {
        const val REPO = "zzChumo/deepseek-harness-connect"

        val GitHub = UpdateFeed(
            latestReleaseUrl = "https://api.github.com/repos/$REPO/releases/latest",
            releasesPageUrl = "https://github.com/$REPO/releases/latest",
            policy = DownloadHostPolicy.GitHub,
        )
    }
}

/** The feed to use right now; an interface so tests can inject a local HTTP server. */
fun interface UpdateFeedSource {
    fun current(): UpdateFeed
}

/** Desktop feed pointing at the downstream `zzChumo/deepseek-harness-connect` GitHub Releases. */
@Singleton
class DefaultUpdateFeedSource @Inject constructor() : UpdateFeedSource {
    override fun current(): UpdateFeed = UpdateFeed.GitHub
}
