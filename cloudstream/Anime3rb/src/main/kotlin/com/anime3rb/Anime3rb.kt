package com.anime3rb

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import common.CfWeb
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Mapped from anime3rb.com pages, 2026-11-29 (Laravel + Livewire site behind a Cloudflare managed challenge).
class Anime3rb : MainAPI() {
    override var mainUrl = "https://anime3rb.com"
    override var name = "Anime3rb"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    private suspend fun doc(url: String): Document = Jsoup.parse(CfWeb.get(url, mainUrl), url)

    // Episode links look like /episode/<slug>/<n>; the anime itself is /titles/<slug>.
    private fun titleUrl(url: String) =
        Regex("""/episode/([^/]+)/""").find(url)?.groupValues?.get(1)?.let { "$mainUrl/titles/$it" } ?: url

    private fun Element.poster() = selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }

    private fun Element.titleCard(): SearchResponse? {
        val a = selectFirst("a[href*=/titles/]") ?: return null
        val name = selectFirst(".title-name")?.text()?.trim() ?: return null
        return newAnimeSearchResponse(name, fixUrl(a.attr("href")), TvType.Anime) {
            posterUrl = poster()
            posterHeaders = CfWeb.headers(mainUrl)
        }
    }

    override val mainPage = mainPageOf(
        "a.video-card" to "الحلقات المثبتة",
        ".title-card" to "أحدث الأنميات",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val home = doc(mainUrl)
        val items = if (request.data == "a.video-card") {
            home.select("a.video-card").mapNotNull { a ->
                val name = a.selectFirst("h3")?.text()?.trim()
                    ?: a.selectFirst("img")?.attr("alt")?.removePrefix("بوستر")?.trim() ?: return@mapNotNull null
                newAnimeSearchResponse(name, titleUrl(fixUrl(a.attr("href"))), TvType.Anime) {
                    posterUrl = a.poster()
                    posterHeaders = CfWeb.headers(mainUrl)
                }
            }
        } else {
            home.select(".title-card").mapNotNull { it.titleCard() }
        }
        return newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        doc("$mainUrl/search?q=${URLEncoder.encode(query, "UTF-8")}").select(".title-card").mapNotNull { it.titleCard() }

    override suspend fun load(url: String): LoadResponse {
        val animeUrl = titleUrl(url)
        val page = doc(animeUrl)
        val heading = page.selectFirst("h1")?.text()?.trim().orEmpty() // e.g. "Naruto ( مسلسل )"
        val title = heading.substringBefore(" (").trim().ifEmpty { heading }
        val type = when {
            "فيلم" in heading -> TvType.AnimeMovie
            "أوفا" in heading || "خاص" in heading -> TvType.OVA
            else -> TvType.Anime
        }
        val status = page.select("*:containsOwn(الحالة:)").firstOrNull()?.nextElementSibling()?.text()

        val episodes = page.select("a[href*=/episode/]").map { fixUrl(it.attr("href")) }.distinct().map { href ->
            newEpisode(href) { episode = href.substringAfterLast('/').toIntOrNull() }
        }
        return newAnimeLoadResponse(title, animeUrl, type) {
            posterUrl = page.selectFirst("img[alt^=بوستر]")?.attr("src")
            posterHeaders = CfWeb.headers(mainUrl)
            plot = page.selectFirst("meta[name=description]")?.attr("content")
            showStatus = when {
                status?.contains("منتهي") == true -> ShowStatus.Completed
                status != null -> ShowStatus.Ongoing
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
        // The signed player URL sits in the Livewire snapshot of the video component as "video_url".
        // Signed in (through the check dialog), it also carries the Premium flag.
        val html = CfWeb.get(data, mainUrl).replace("&quot;", "\"").replace("\\/", "/")
        val player = Regex(""""video_url":"(https://video\.vid3rb\.com/player/[^"]+)"""").find(html)
            ?.groupValues?.get(1)?.replace("&amp;", "&") ?: return false

        // The player page lists direct MP4 files: var video_sources = [{"src","type","label","res"}, …]
        val page = app.get(player, referer = "$mainUrl/").text
        // The page first declares `var video_sources = [];`, then assigns the real list further down.
        val sources = Regex("""var video_sources\s*=\s*(\[.*?]);""", RegexOption.DOT_MATCHES_ALL).findAll(page)
            .map { it.groupValues[1] }.firstOrNull { it.replace(" ", "") != "[]" } ?: return false
        val list = runCatching { JSONArray(sources) }.getOrNull() ?: return false
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            val src = s.optString("src").takeIf { it.startsWith("http") } ?: continue
            val label = s.optString("label").ifBlank { name }
            callback(
                newExtractorLink(name, label, src, ExtractorLinkType.VIDEO) {
                    referer = "https://video.vid3rb.com/"
                    // res is e.g. "1080" or "10802" for "1080p Premium"
                    quality = s.optString("res").take(4).toIntOrNull() ?: Qualities.Unknown.value
                }
            )
        }
        return true
    }
}
