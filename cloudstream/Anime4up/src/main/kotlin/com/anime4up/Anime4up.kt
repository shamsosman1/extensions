package com.anime4up

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Selectors and endpoints from w1.anime4up.rest pages, 2026-11-29. No Cloudflare challenge on this site.
class Anime4up : MainAPI() {
    override var mainUrl = "https://w1.anime4up.rest"
    override var name = "Anime4up"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    private suspend fun doc(url: String): Document = app.get(url, referer = mainUrl).document

    private fun typeOf(card: Element) = when (card.selectFirst(".anime-card-type")?.text()?.trim()?.lowercase()) {
        "movie" -> TvType.AnimeMovie
        "ova", "ona", "special" -> TvType.OVA
        else -> TvType.Anime
    }

    // Every list on the site (home, search, episode lists) uses the same .anime-card-themex card.
    private fun Element.toResult(): SearchResponse? {
        val a = selectFirst(".anime-card-title h3 a") ?: return null
        return newAnimeSearchResponse(a.text().trim(), fixUrl(a.attr("href")), typeOf(this)) {
            posterUrl = selectFirst("img")?.let { it.attr("data-image").ifBlank { it.attr("src") } }
        }
    }

    override val mainPage = mainPageOf(
        "#wa-latest-episodes-grid .anime-card-themex" to "أخر الحلقات المضافة",
        ".main-widget:has(h3:contains(المثبتة)) .anime-card-themex" to "الأنميات المثبتة",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = doc(mainUrl).select(request.data).mapNotNull { it.toResult() }.distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        doc("$mainUrl/?search_param=animes&s=${URLEncoder.encode(query, "UTF-8")}")
            .select(".anime-card-themex").mapNotNull { it.toResult() }

    override suspend fun load(url: String): LoadResponse {
        val page = doc(url)
        val title = page.selectFirst("h1.anime-details-title")?.text()?.trim().orEmpty()

        // Episodes are paginated (/page/N/, newest first); the last page number is in the pager links.
        val last = page.select("a[href*=/page/]").mapNotNull {
            Regex("""/page/(\d+)/""").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull() ?: 1
        val pages = listOf(page) + (2..last).map { doc("${url.trimEnd('/')}/page/$it/") }
        val links = pages.flatMap { it.select(".anime-card-themex .ep_num a") }
            .ifEmpty { page.select("a.anime-first-ep") } // movies: one "watch now" link
        val episodes = links.distinctBy { it.attr("href") }.map { a ->
            newEpisode(fixUrl(a.attr("href"))) {
                episode = Regex("""\d+""").find(a.text())?.value?.toIntOrNull()
            }
        }.sortedBy { it.episode ?: 0 }

        val type = when (page.selectFirst(".anime-info a[href*=anime-type]")?.text()?.trim()?.lowercase()) {
            "movie" -> TvType.AnimeMovie
            "ova", "ona", "special" -> TvType.OVA
            else -> TvType.Anime
        }
        return newAnimeLoadResponse(title, url, type) {
            posterUrl = page.selectFirst(".anime-thumbnail img")?.attr("src")
            plot = page.selectFirst(".anime-story")?.text()
            tags = page.select(".anime-genres a").map { it.text().trim() }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val page = app.get(data, referer = mainUrl)
        val episodeId = Regex("""const episodeId = (\d+)""").find(page.text)?.groupValues?.get(1) ?: return false
        val servers = page.document.select("#episode-servers li[data-watch]")
        servers.forEach { li ->
            runCatching {
                // The page POSTs the server token back to the episode URL and gets the embed URL.
                val play = app.post(
                    "$data?a4sl_media=1",
                    data = mapOf("ep" to episodeId, "kind" to "watch", "id" to li.attr("data-watch")),
                    headers = mapOf("Accept" to "application/json"),
                    referer = data,
                ).parsedSafe<Play>()?.play ?: return@runCatching
                if ("/Anime4up-S" in play) own(play, data, li.text().trim(), callback)
                else loadExtractor(play, data, subtitleCallback, callback) // megamax, ok.ru, dood, uqload, mp4upload…
            }
        }
        return servers.isNotEmpty()
    }

    private data class Play(val play: String?)

    // The site's own servers (anime4up1/2): a player page with `let streamUrl = "<signed HLS URL>"`.
    private suspend fun own(url: String, referer: String, label: String, callback: (ExtractorLink) -> Unit) {
        val stream = Regex("""let streamUrl = "([^"]+)"""").find(app.get(url, referer = referer).text)
            ?.groupValues?.get(1) ?: return
        callback(
            newExtractorLink(name, label, stream, ExtractorLinkType.M3U8) {
                this.referer = mainUrl + "/"
                quality = Qualities.Unknown.value
            }
        )
    }
}
