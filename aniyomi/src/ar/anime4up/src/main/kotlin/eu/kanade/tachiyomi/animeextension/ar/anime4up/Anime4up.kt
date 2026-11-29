package eu.kanade.tachiyomi.animeextension.ar.anime4up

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
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// Same selectors and endpoints as cloudstream/Anime4up (w1.anime4up.rest, 2026-11-29).
class Anime4up : AnimeHttpSource() {
    override val name = "Anime4up"
    override val baseUrl = "https://w1.anime4up.rest"
    override val lang = "ar"
    override val supportsLatest = true
    override val supportsRelatedAnime = false

    // The phone's real WebView UA: if Cloudflare ever challenges, "Open in WebView" passes with the same identity.
    override fun headersBuilder() = super.headersBuilder()
        .set("User-Agent", WebSettings.getDefaultUserAgent(Injekt.get<Application>()))

    private suspend fun text(url: String, referer: String = baseUrl): String =
        client.newCall(GET(url, headersBuilder().set("Referer", referer).build())).awaitSuccess().use { it.body.string() }

    private suspend fun doc(url: String): Document = Jsoup.parse(text(url), url)

    // Every list on the site uses the same .anime-card-themex card.
    private fun Element.toAnime(): SAnime? {
        val a = selectFirst(".anime-card-title h3 a") ?: return null
        return SAnime.create().apply {
            setUrlWithoutDomain(a.absUrl("href"))
            title = a.text().trim()
            thumbnail_url = selectFirst("img")?.let { it.absUrl("data-image").ifBlank { it.absUrl("src") } }
        }
    }

    private suspend fun home(selector: String) =
        AnimesPage(doc(baseUrl).select(selector).mapNotNull { it.toAnime() }.distinctBy { it.url }, false)

    override suspend fun getPopularAnime(page: Int) = home(".main-widget:has(h3:contains(المثبتة)) .anime-card-themex")

    override suspend fun getLatestUpdates(page: Int) = home("#wa-latest-episodes-grid .anime-card-themex")

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val url = baseUrl.toHttpUrl().newBuilder()
            .apply { if (page > 1) addPathSegments("page/$page/") }
            .addQueryParameter("search_param", "animes")
            .addQueryParameter("s", query)
            .build().toString()
        val page = doc(url)
        return AnimesPage(page.select(".anime-card-themex").mapNotNull { it.toAnime() }, page.selectFirst("a.next") != null)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val page = doc(baseUrl + anime.url)
        return SAnime.create().apply {
            title = page.selectFirst("h1.anime-details-title")?.text()?.trim().orEmpty().ifEmpty { anime.title }
            thumbnail_url = page.selectFirst(".anime-thumbnail img")?.absUrl("src")
            description = page.selectFirst(".anime-story")?.text()
            genre = page.select(".anime-genres a").joinToString { it.text().trim() }
            status = SAnime.UNKNOWN
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val url = baseUrl + anime.url
        val first = doc(url)
        // Episodes are paginated (/page/N/, newest first); the last page number is in the pager links.
        val last = first.select("a[href*=/page/]").mapNotNull {
            Regex("""/page/(\d+)/""").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull() ?: 1
        val pages = listOf(first) + (2..last).map { doc("${url.trimEnd('/')}/page/$it/") }
        val links = pages.flatMap { it.select(".anime-card-themex .ep_num a") }
            .ifEmpty { first.select("a.anime-first-ep") } // movies: one "watch now" link
        return links.distinctBy { it.attr("href") }.map { a ->
            val number = Regex("""\d+""").find(a.text())?.value
            SEpisode.create().apply {
                setUrlWithoutDomain(a.absUrl("href"))
                name = a.text().trim().ifEmpty { "الحلقة ${number ?: 1}" }
                episode_number = number?.toFloatOrNull() ?: 1f
            }
        }.sortedByDescending { it.episode_number } // Aniyomi expects newest first
    }

    // shortcut: only the site's own HLS servers (anime4up1/2); megamax, ok.ru, dood… need extractors this repo doesn't have yet.
    override suspend fun getHosterList(episode: SEpisode): List<Hoster> {
        // Aniyomi stores the path decoded (Arabic letters); re-encode it, since it also goes into the Referer header.
        val url = (baseUrl + episode.url).toHttpUrl().toString()
        val html = text(url)
        val episodeId = Regex("""const episodeId = (\d+)""").find(html)?.groupValues?.get(1) ?: return emptyList()
        return Jsoup.parse(html, url).select("#episode-servers li[data-watch]").mapNotNull { li ->
            val label = li.selectFirst(".watch-server-name")?.text()?.trim().orEmpty()
            if (!label.startsWith("anime4up")) return@mapNotNull null
            // The page POSTs the server token back to the episode URL and gets {"play": "<embed url>"}.
            val body = FormBody.Builder().add("ep", episodeId).add("kind", "watch").add("id", li.attr("data-watch")).build()
            val headers = headersBuilder().set("Referer", url).set("Accept", "application/json").build()
            val play = runCatching {
                client.newCall(POST("$url?a4sl_media=1", headers, body)).awaitSuccess().use {
                    Json.parseToJsonElement(it.body.string()).jsonObject["play"]?.jsonPrimitive?.content
                }
            }.getOrNull() ?: return@mapNotNull null
            Hoster(hosterUrl = play, hosterName = label)
        }
    }

    // The own servers' player page holds `let streamUrl = "<signed HLS URL>"`.
    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val stream = Regex("""let streamUrl = "([^"]+)"""").find(text(hoster.hosterUrl))?.groupValues?.get(1)
            ?: return emptyList()
        return listOf(Video(videoUrl = stream, videoTitle = hoster.hosterName, headers = headersBuilder().set("Referer", "$baseUrl/").build()))
    }
}
