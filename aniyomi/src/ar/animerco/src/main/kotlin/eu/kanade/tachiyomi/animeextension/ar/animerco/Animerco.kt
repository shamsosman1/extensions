package eu.kanade.tachiyomi.animeextension.ar.animerco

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
import java.net.URLDecoder

// Same mapping as cloudstream/Animerco (jet.animerco.org, 2026-11-30). Behind a Cloudflare managed challenge:
// the user passes it through "Open in WebView"; the cookies are shared.
// Structure: /animes/<slug> → /seasons/<slug> → /episodes/<slug>; films are /movies/<slug>.
class Animerco : AnimeHttpSource() {
    override val name = "Animerco"
    override val baseUrl = "https://jet.animerco.org"
    override val lang = "ar"
    override val supportsLatest = true
    override val supportsRelatedAnime = false

    // The clearance cookie only works with the User-Agent that earned it: use the phone's real WebView UA.
    override fun headersBuilder() = super.headersBuilder()
        .set("User-Agent", WebSettings.getDefaultUserAgent(Injekt.get<Application>()))

    private suspend fun text(url: String, referer: String = "$baseUrl/"): String =
        client.newCall(GET(url, headersBuilder().set("Referer", referer).build())).awaitSuccess().use { it.body.string() }

    private suspend fun doc(url: String): Document = Jsoup.parse(text(url), url)

    // Paths deeper than the listing itself (skips menu links such as /animes/ or /seasons/).
    private fun Document.links(kind: String) = select("a[href*=/$kind/]").map { it.absUrl("href") }
        .filter { it.toHttpUrl().pathSegments.filter(String::isNotEmpty).size >= 2 && "/page/" !in it }.distinct()

    // Listing cards: .anime-card a.image[data-src][title]; search: .search-card a.image + .info h3.
    private fun Element.toAnime(): SAnime? {
        val a = selectFirst("a.image[href]") ?: return null
        return SAnime.create().apply {
            setUrlWithoutDomain(a.absUrl("href"))
            title = a.attr("title").ifBlank { selectFirst(".info h3, h3")?.text().orEmpty() }.trim().ifEmpty { return null }
            thumbnail_url = a.absUrl("data-src").ifBlank { null }
        }
    }

    private suspend fun listing(path: String, page: Int): AnimesPage {
        val list = doc("$baseUrl/$path/page/$page/")
        return AnimesPage(list.select(".anime-card").mapNotNull { it.toAnime() }, list.selectFirst("a[href*=/page/${page + 1}/]") != null)
    }

    override suspend fun getPopularAnime(page: Int) = listing("animes", page)

    override suspend fun getLatestUpdates(page: Int) = listing("movies", page)

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val url = baseUrl.toHttpUrl().newBuilder().addQueryParameter("s", query).build().toString()
        return AnimesPage(doc(url).select(".search-card").mapNotNull { it.toAnime() }, false)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val page = doc(baseUrl + anime.url)
        return SAnime.create().apply {
            title = page.selectFirst("h1")?.text()?.trim().orEmpty().ifEmpty { anime.title }
            thumbnail_url = page.selectFirst("div.image[data-src], a.image[data-src]")?.absUrl("data-src")
            description = page.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
            genre = page.select(".genres a").joinToString { it.text().trim() }
            status = SAnime.UNKNOWN
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val url = baseUrl + anime.url
        if ("/movies/" in url) {
            return listOf(SEpisode.create().apply { this.url = anime.url; name = "الفيلم"; episode_number = 1f })
        }
        val page = doc(url)
        val seasons = page.links("seasons").ifEmpty { listOf(url) }
        return seasons.flatMapIndexed { i, seasonUrl ->
            val season = if (seasonUrl == url) page else doc(seasonUrl)
            season.links("episodes").map { ep ->
                val number = Regex("""(\d+)""").find(URLDecoder.decode(ep, "UTF-8").substringAfter("الحلقة"))?.value
                SEpisode.create().apply {
                    setUrlWithoutDomain(ep)
                    name = (if (seasons.size > 1) "الموسم ${i + 1} - " else "") + "الحلقة ${number ?: "?"}"
                    episode_number = (number?.toFloatOrNull() ?: 0f) + i * 1000 // keeps seasons in order
                }
            }
        }.sortedByDescending { it.episode_number } // Aniyomi expects newest first
    }

    // shortcut: only hosts with plain MP4 links (mp4upload, yourupload); google/mega/sibnet need more work.
    override suspend fun getHosterList(episode: SEpisode): List<Hoster> {
        val url = (baseUrl + episode.url).toHttpUrl().toString() // Aniyomi stores the path decoded (Arabic)
        return doc(url).select("a.option[data-embed-url]").mapNotNull { o ->
            val label = o.text().trim()
            if (!label.contains("mp4upload", true) && !label.contains("yourupload", true)) return@mapNotNull null
            Hoster(hosterUrl = o.absUrl("data-embed-url"), hosterName = label)
        }
    }

    // The pre-signed /player/?pnonce=… page just iframes the host's embed page.
    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val embed = Jsoup.parse(text(hoster.hosterUrl)).selectFirst("iframe")?.attr("src")
            ?.let { if (it.startsWith("//")) "https:$it" else it } ?: return emptyList()
        val host = embed.toHttpUrl().host
        val page = text(embed, "$baseUrl/")
        val mp4 = when {
            "mp4upload" in host -> Regex("""src:\s*"(https?://[^"]+\.mp4[^"]*)"""").find(page)
            "yourupload" in host -> Regex("""file:\s*'(https?://[^']+\.mp4[^']*)'""").find(page)
            else -> null
        }?.groupValues?.get(1) ?: return emptyList()
        val headers = headersBuilder().set("Referer", "https://$host/").build()
        return listOf(Video(videoUrl = mp4, videoTitle = hoster.hosterName, headers = headers))
    }
}
