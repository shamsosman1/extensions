package eu.kanade.tachiyomi.animeextension.ar.anime3rb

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// Same mapping as cloudstream/Anime3rb (anime3rb.com, 2026-11-29). Behind a Cloudflare managed challenge:
// the user passes it (and can sign in for Premium) through "Open in WebView"; the cookies are shared.
class Anime3rb : AnimeHttpSource() {
    override val name = "Anime3rb"
    override val baseUrl = "https://anime3rb.com"
    override val lang = "ar"
    override val supportsLatest = true
    override val supportsRelatedAnime = false

    // The clearance cookie only works with the User-Agent that earned it: use the phone's real WebView UA.
    override fun headersBuilder() = super.headersBuilder()
        .set("User-Agent", WebSettings.getDefaultUserAgent(Injekt.get<Application>()))

    private suspend fun text(url: String, referer: String = "$baseUrl/"): String =
        client.newCall(GET(url, headersBuilder().set("Referer", referer).build())).awaitSuccess().use { it.body.string() }

    private suspend fun doc(url: String): Document = Jsoup.parse(text(url), url)

    // Episode links look like /episode/<slug>/<n>; the anime itself is /titles/<slug>.
    private fun titlePath(url: String) = Regex("""/episode/([^/]+)/""").find(url)?.groupValues?.get(1)?.let { "/titles/$it" }

    private fun Element.titleCard(): SAnime? {
        val a = selectFirst("a[href*=/titles/]") ?: return null
        return SAnime.create().apply {
            setUrlWithoutDomain(a.absUrl("href"))
            title = selectFirst(".title-name")?.text()?.trim() ?: return null
            thumbnail_url = selectFirst("img")?.absUrl("src")
        }
    }

    override suspend fun getPopularAnime(page: Int): AnimesPage =
        AnimesPage(doc(baseUrl).select(".title-card").mapNotNull { it.titleCard() }.distinctBy { it.url }, false)

    // Home episode cards (pinned / latest) link to episodes; turn them into their anime.
    override suspend fun getLatestUpdates(page: Int): AnimesPage {
        val items = doc(baseUrl).select("a.video-card").mapNotNull { a ->
            val path = titlePath(a.absUrl("href")) ?: return@mapNotNull null
            SAnime.create().apply {
                url = path
                title = a.selectFirst("h3")?.text()?.trim()
                    ?: a.selectFirst("img")?.attr("alt")?.removePrefix("بوستر")?.trim() ?: return@mapNotNull null
                thumbnail_url = a.selectFirst("img")?.absUrl("src")
            }
        }
        return AnimesPage(items.distinctBy { it.url }, false)
    }

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val url = "$baseUrl/search".toHttpUrl().newBuilder().addQueryParameter("q", query).build().toString()
        return AnimesPage(doc(url).select(".title-card").mapNotNull { it.titleCard() }, false)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val page = doc(baseUrl + anime.url)
        val heading = page.selectFirst("h1")?.text()?.trim().orEmpty() // e.g. "Naruto ( مسلسل )"
        val status = page.select("*:containsOwn(الحالة:)").firstOrNull()?.nextElementSibling()?.text()
        return SAnime.create().apply {
            title = heading.substringBefore(" (").trim().ifEmpty { anime.title }
            thumbnail_url = page.selectFirst("img[alt^=بوستر]")?.absUrl("src")
            description = page.selectFirst("meta[name=description]")?.attr("content")
            this.status = when {
                status?.contains("منتهي") == true -> SAnime.COMPLETED
                status != null -> SAnime.ONGOING
                else -> SAnime.UNKNOWN
            }
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> =
        doc(baseUrl + anime.url).select("a[href*=/episode/]").map { it.absUrl("href") }.distinct().map { href ->
            val number = href.substringAfterLast('/')
            SEpisode.create().apply {
                setUrlWithoutDomain(href)
                name = "الحلقة $number"
                episode_number = number.toFloatOrNull() ?: 1f
            }
        }.sortedByDescending { it.episode_number } // Aniyomi expects newest first

    // The signed player URL sits in the Livewire snapshot of the video component as "video_url".
    // Signed in (through "Open in WebView"), it also carries the Premium flag.
    override suspend fun getHosterList(episode: SEpisode): List<Hoster> {
        val html = text((baseUrl + episode.url).toHttpUrl().toString()).replace("&quot;", "\"").replace("\\/", "/")
        val player = Regex(""""video_url":"(https://video\.vid3rb\.com/player/[^"]+)"""").find(html)
            ?.groupValues?.get(1)?.replace("&amp;", "&") ?: return emptyList()
        return listOf(Hoster(hosterUrl = player, hosterName = "Anime3rb"))
    }

    // The player page lists direct MP4 files: var video_sources = [{"src","type","label","res"}, …]
    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val page = text(hoster.hosterUrl)
        // The page first declares `var video_sources = [];`, then assigns the real list further down.
        val sources = Regex("""var video_sources\s*=\s*(\[.*?]);""", RegexOption.DOT_MATCHES_ALL).findAll(page)
            .map { it.groupValues[1] }.firstOrNull { it.replace(" ", "") != "[]" } ?: return emptyList()
        val headers = headersBuilder().set("Referer", "https://video.vid3rb.com/").build()
        return Json.parseToJsonElement(sources).jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            val src = o["src"]?.jsonPrimitive?.content?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            Video(
                videoUrl = src,
                videoTitle = o["label"]?.jsonPrimitive?.content ?: name,
                resolution = o["res"]?.jsonPrimitive?.content?.take(4)?.toIntOrNull(), // "10802" = 1080p Premium
                headers = headers,
            )
        }.sortedByDescending { it.resolution ?: 0 }
    }
}
