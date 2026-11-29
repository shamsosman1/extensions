package com.animerco

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import common.CfWeb
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

// Mapped from jet.animerco.org pages, 2026-11-30 (WordPress, Mirai theme, behind a Cloudflare managed challenge).
// Structure: /animes/<slug> → /seasons/<slug> → /episodes/<slug>; films are /movies/<slug>.
class Animerco : MainAPI() {
    override var mainUrl = "https://jet.animerco.org"
    override var name = "Animerco"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    private suspend fun doc(url: String): Document = Jsoup.parse(CfWeb.get(url, mainUrl), url)

    // Paths deeper than the listing itself (skips menu links such as /animes/ or /seasons/).
    private fun Document.links(kind: String) = select("a[href*=/$kind/]").map { fixUrl(it.attr("href")) }
        .filter { java.net.URI(it).path.trim('/').split('/').size >= 2 && "/page/" !in it }.distinct()

    // Listing cards: .anime-card a.image[data-src][title]; search: .search-card a.image + .info h3.
    private fun Element.toResult(): SearchResponse? {
        val a = selectFirst("a.image[href]") ?: return null
        val href = fixUrl(a.attr("href"))
        val title = a.attr("title").ifBlank { selectFirst(".info h3, h3")?.text().orEmpty() }.trim()
        if (title.isEmpty()) return null
        val type = if ("/movies/" in href) TvType.AnimeMovie else TvType.Anime
        return newAnimeSearchResponse(title, href, type) {
            posterUrl = a.attr("data-src").ifBlank { null }
            posterHeaders = CfWeb.headers(mainUrl)
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/animes/page/" to "قائمة الأنمي",
        "$mainUrl/movies/page/" to "قائمة الأفلام",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val list = doc("${request.data}$page/")
        val items = list.select(".anime-card").mapNotNull { it.toResult() }
        return newHomePageResponse(request.name, items, hasNext = list.selectFirst("a[href*=/page/${page + 1}/]") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        doc("$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}").select(".search-card").mapNotNull { it.toResult() }

    private fun episodeNumber(url: String) =
        Regex("""(\d+)""").findAll(URLDecoder.decode(url, "UTF-8").substringAfter("الحلقة")).firstOrNull()?.value?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse {
        val page = doc(url)
        val title = page.selectFirst("h1")?.text()?.trim().orEmpty()
        val poster = page.selectFirst("div.image[data-src], a.image[data-src]")?.attr("data-src")
        val plot = page.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
        val tags = page.select(".genres a").map { it.text().trim() }

        if ("/movies/" in url) {
            return newMovieLoadResponse(title, url, TvType.AnimeMovie, url) {
                posterUrl = poster
                posterHeaders = CfWeb.headers(mainUrl)
                this.plot = plot
                this.tags = tags
            }
        }

        // One request per season page; each lists its episodes.
        val seasons = page.links("seasons")
        val episodes = seasons.ifEmpty { listOf(url) }.mapIndexed { i, seasonUrl ->
            val season = if (seasonUrl == url) page else doc(seasonUrl)
            season.links("episodes").map { ep ->
                newEpisode(ep) {
                    this.season = i + 1
                    episode = episodeNumber(ep)
                }
            }
        }.flatten()

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            posterHeaders = CfWeb.headers(mainUrl)
            this.plot = plot
            this.tags = tags
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        // Each server button carries a pre-signed /player/?pnonce=… page that just iframes the host.
        val options = doc(data).select("a.option[data-embed-url]")
        options.forEach { o ->
            runCatching {
                val embed = Jsoup.parse(CfWeb.get(o.attr("data-embed-url"), mainUrl)).selectFirst("iframe")?.attr("src")
                    ?: return@runCatching
                loadExtractor(fixUrl(embed), "$mainUrl/", subtitleCallback, callback) // mp4upload, yourupload, gdrive, sibnet…
            }
        }
        return options.isNotEmpty()
    }
}
