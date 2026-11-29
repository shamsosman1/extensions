package com.animeblkom

import com.lagradost.cloudstream3.*
import common.CfWeb
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Selectors come from pages saved 2026-11-29 (home, search, /anime/naruto, /watch/naruto/1).
class AnimeBlkom : MainAPI() {
    override var mainUrl = "https://www.animeblkom.com"
    override var name = "AnimeBlkom"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    // animeblkom.com is behind a Cloudflare managed challenge, so its pages go through CfWeb.
    // The video host (bkvideo.site) isn't, so plain HTTP is fine there.
    private suspend fun doc(url: String, referer: String = mainUrl): Document =
        if ("animeblkom.com" in url) Jsoup.parse(CfWeb.get(url, mainUrl), url)
        else app.get(url, referer = referer).document

    private fun typeOf(url: String) = when {
        "/movie/" in url -> TvType.AnimeMovie
        "/ova/" in url || "/special/" in url -> TvType.OVA
        else -> TvType.Anime
    }

    private fun Element.poster(): String? =
        selectFirst("img")?.let { img -> img.attr("data-original").ifBlank { img.attr("data-src") } }
            ?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }

    // Home sections are episode cards linking to /watch/<slug>/<n>; load() follows them to the anime page.
    override val mainPage = mainPageOf(
        ".eps-slider .item.episode" to "الانميات المتجددة",
        ".recent-episode" to "آخر الحلقات المضافة",
    )

    // Both home rows come from the same page; fetch it once per minute, not once per row.
    private var home: Pair<Long, Document>? = null

    private suspend fun homeDoc(): Document = home?.takeIf { System.currentTimeMillis() - it.first < 60_000 }?.second
        ?: doc(mainUrl).also { home = System.currentTimeMillis() to it }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = homeDoc().select(request.data).mapNotNull { el ->
            val href = el.selectFirst("a[href*=/watch/]")?.attr("href") ?: return@mapNotNull null
            val title = el.selectFirst(".name")?.text() ?: return@mapNotNull null
            newAnimeSearchResponse(title, fixUrl(href), TvType.Anime) {
                posterUrl = el.poster()
                posterHeaders = CfWeb.headers(mainUrl)
            }
        }.distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        doc("$mainUrl/search?query=${URLEncoder.encode(query, "UTF-8")}").select(".content-inner").mapNotNull { el ->
            val a = el.selectFirst(".name a") ?: return@mapNotNull null
            val href = fixUrl(a.attr("href"))
            newAnimeSearchResponse(a.text(), href, typeOf(href)) {
                posterUrl = el.poster()
                posterHeaders = CfWeb.headers(mainUrl)
            }
        }

    override suspend fun load(url: String): LoadResponse {
        var page = doc(url)
        var animeUrl = url
        if ("/watch/" in url) {
            page.selectFirst(".anime-name a")?.attr("href")?.let { animeUrl = fixUrl(it); page = doc(animeUrl) }
        }
        val info = page.selectFirst(".anime-info") ?: page
        val title = info.selectFirst(".name h1")?.ownText()?.trim().orEmpty().ifEmpty { page.title() }
        fun row(head: String) = info.select(".info-table > div")
            .firstOrNull { it.selectFirst(".head")?.text()?.contains(head) == true }?.selectFirst(".info")?.text()

        // shortcut: movies/OVAs without li.episode-link fall back to any /watch/ link in the info block; unverified on a real movie page.
        val links = page.select("li.episode-link a").ifEmpty { info.select("a[href*=/watch/]") }
        val episodes = links.distinctBy { it.attr("href") }.map { a ->
            val href = fixUrl(a.attr("href"))
            newEpisode(href) { episode = href.substringAfterLast('/').toIntOrNull() }
        }

        return newAnimeLoadResponse(title, animeUrl, typeOf(animeUrl)) {
            posterUrl = info.selectFirst(".poster")?.poster()
            posterHeaders = CfWeb.headers(mainUrl)
            plot = info.selectFirst(".story")?.text()
            tags = info.select(".genres a").map { it.text() }
            year = row("تاريخ الانتاج")?.take(4)?.toIntOrNull()
            showStatus = when {
                row("حالة")?.contains("منتهي") == true -> ShowStatus.Completed
                row("حالة")?.contains("مستمر") == true -> ShowStatus.Ongoing
                else -> null
            }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val servers = doc(data).select("span.server a[data-src]").map { fixUrl(it.attr("data-src")) }
        servers.forEach { src ->
            runCatching {
                if ("bkvideo." in src) blkom(src, data, callback)
                else loadExtractor(src, data, subtitleCallback, callback) // Mp4upload, Google Drive, …
            }
        }
        return servers.isNotEmpty()
    }

    // Blkom's own player: plain <source src=…mp4 res=360|480> tags with short-lived signed URLs.
    private suspend fun blkom(embed: String, referer: String, callback: (ExtractorLink) -> Unit) {
        doc(embed, referer).select("source[src]").forEach { s ->
            callback(
                newExtractorLink(name, "Blkom ${s.attr("label")}".trim(), s.attr("src"), ExtractorLinkType.VIDEO) {
                    this.referer = embed
                    quality = s.attr("res").toIntOrNull() ?: Qualities.Unknown.value
                }
            )
        }
    }
}
