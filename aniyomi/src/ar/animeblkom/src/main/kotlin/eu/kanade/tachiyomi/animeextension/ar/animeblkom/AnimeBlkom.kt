package eu.kanade.tachiyomi.animeextension.ar.animeblkom

import android.app.Application
import android.webkit.WebSettings
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// Same selectors as cloudstream/AnimeBlkom (pages saved 2026-11-29).
// Cloudflare: the app's default client already solves the challenge in a WebView.
class AnimeBlkom : AnimeHttpSource() {
    override val name = "AnimeBlkom"
    override val baseUrl = "https://www.animeblkom.com"
    override val lang = "ar"
    override val supportsLatest = true
    override val supportsRelatedAnime = false

    // Cloudflare's managed challenge loops forever when the User-Agent claims a different Chrome than the
    // WebView engine (Aniyomi's default UA is a fixed older Chrome). Use this phone's real WebView UA, so
    // "Open in WebView" can pass the check and our requests reuse its cookie with the same identity.
    override fun headersBuilder() = super.headersBuilder()
        .set("User-Agent", WebSettings.getDefaultUserAgent(Injekt.get<Application>()))

    private suspend fun doc(url: String, referer: String = baseUrl): Document {
        val headers = headersBuilder().set("Referer", referer).build()
        return client.newCall(GET(url, headers)).awaitSuccess().use { Jsoup.parse(it.body.string(), url) }
    }

    private fun Element.poster(): String? =
        selectFirst("img")?.let { img -> img.absUrl("data-original").ifBlank { img.absUrl("data-src") } }?.ifBlank { null }

    // ============================== Browse ===============================

    // Home cards are episodes (/watch/<slug>/<n>); details and episodes follow them to the anime page.
    private suspend fun homeCards(selector: String) = AnimesPage(
        doc(baseUrl).select(selector).mapNotNull { el ->
            val href = el.selectFirst("a[href*=/watch/]")?.absUrl("href") ?: return@mapNotNull null
            val title = el.selectFirst(".name")?.text() ?: return@mapNotNull null
            SAnime.create().apply {
                setUrlWithoutDomain(href)
                this.title = title
                thumbnail_url = el.poster()
            }
        }.distinctBy { it.url },
        false,
    )

    override suspend fun getPopularAnime(page: Int) = homeCards(".eps-slider .item.episode")

    override suspend fun getLatestUpdates(page: Int) = homeCards(".recent-episode")

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val url = "$baseUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("page", page.toString())
            .build().toString()
        val page = doc(url)
        val items = page.select(".content-inner").mapNotNull { el ->
            val a = el.selectFirst(".name a") ?: return@mapNotNull null
            SAnime.create().apply {
                setUrlWithoutDomain(a.absUrl("href"))
                title = a.text()
                thumbnail_url = el.poster()
            }
        }
        return AnimesPage(items, page.selectFirst("a[rel=next]") != null)
    }

    // ============================== Details ==============================

    private suspend fun animePage(anime: SAnime): Document {
        val page = doc(baseUrl + anime.url)
        if ("/watch/" !in anime.url) return page
        return page.selectFirst(".anime-name a")?.absUrl("href")?.let { doc(it) } ?: page
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val info = animePage(anime).selectFirst(".anime-info") ?: return anime
        fun row(head: String) = info.select(".info-table > div")
            .firstOrNull { it.selectFirst(".head")?.text()?.contains(head) == true }?.selectFirst(".info")?.text()
        return SAnime.create().apply {
            title = info.selectFirst(".name h1")?.ownText()?.trim().orEmpty().ifEmpty { anime.title }
            thumbnail_url = info.selectFirst(".poster")?.poster()
            description = info.selectFirst(".story")?.text()
            genre = info.select(".genres a").joinToString { it.text() }
            author = info.selectFirst(".info-cards a[href*=studios]")?.text()
            status = when {
                row("حالة")?.contains("منتهي") == true -> SAnime.COMPLETED
                row("حالة")?.contains("مستمر") == true -> SAnime.ONGOING
                else -> SAnime.UNKNOWN
            }
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val page = animePage(anime)
        // shortcut: movies/OVAs without li.episode-link fall back to any /watch/ link in the info block; unverified on a real movie page.
        val links = page.select("li.episode-link a").ifEmpty { page.select(".anime-info a[href*=/watch/]") }
        return links.distinctBy { it.attr("href") }.map { a ->
            val href = a.absUrl("href")
            val number = href.substringAfterLast('/')
            SEpisode.create().apply {
                setUrlWithoutDomain(href)
                name = "الحلقة $number"
                episode_number = number.toFloatOrNull() ?: 1f
            }
        }.reversed() // Aniyomi expects newest first
    }

    // ============================== Video ================================

    // shortcut: only the site's own "Blkom" server; Mp4upload/Google need extractors this repo doesn't have yet.
    override suspend fun getHosterList(episode: SEpisode): List<Hoster> =
        doc(baseUrl + episode.url).select("span.server a[data-src*=bkvideo.]").map {
            Hoster(hosterUrl = it.absUrl("data-src"), hosterName = it.text().trim())
        }

    // The embed has plain <source src=…mp4 res=360|480> tags with short-lived signed URLs.
    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val headers = headersBuilder().set("Referer", hoster.hosterUrl).build()
        return doc(hoster.hosterUrl).select("source[src]").map { s ->
            Video(
                videoUrl = s.absUrl("src"),
                videoTitle = "${hoster.hosterName} ${s.attr("label")}".trim(),
                resolution = s.attr("res").toIntOrNull(),
                headers = headers,
            )
        }.sortedByDescending { it.resolution ?: 0 }
    }
}
