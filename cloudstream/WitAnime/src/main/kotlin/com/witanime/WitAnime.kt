package com.witanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import common.CfWeb
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

// Mapped from witanime.site, 2026-11-30. witanime.net is the landing domain that links to the current one.
// Cards: a[href*=/anime/|/movie/] with img[alt]; episodes: /watch/<slug>/<n>; films: /watch/movie/<slug>.
class WitAnime : MainAPI() {
    override var mainUrl = "https://witanime.site"
    override var name = "WitAnime"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    private suspend fun doc(url: String): Document = Jsoup.parse(CfWeb.get(url, mainUrl), url)

    private fun Document.cards() = select("a[href*=/anime/], a[href*=/movie/]").mapNotNull { a ->
        val img = a.selectFirst("img") ?: return@mapNotNull null
        val href = fixUrl(a.attr("href"))
        newAnimeSearchResponse(img.attr("alt").trim(), href, if ("/movie/" in href) TvType.AnimeMovie else TvType.Anime) {
            posterUrl = img.attr("src")
        }
    }.distinctBy { it.url }

    override val mainPage = mainPageOf("$mainUrl/browse/page/" to "قائمة الأنمي", "$mainUrl/movies/page/" to "الأفلام")

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val list = doc("${request.data}$page")
        return newHomePageResponse(request.name, list.cards(), hasNext = list.selectFirst("a[href*=/page/${page + 1}]") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        doc("$mainUrl/search?q=${URLEncoder.encode(query, "UTF-8")}").cards()

    override suspend fun load(url: String): LoadResponse {
        val page = doc(url)
        val title = page.selectFirst("h1")?.text()?.trim().orEmpty()
        val poster = page.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = page.selectFirst("meta[name=description]")?.attr("content")
        if ("/movie/" in url) {
            val watch = page.selectFirst("a[href*=/watch/movie/]")?.attr("href")?.let(::fixUrl) ?: url
            return newMovieLoadResponse(title, url, TvType.AnimeMovie, watch) { posterUrl = poster; this.plot = plot }
        }
        val slug = url.trimEnd('/').substringAfterLast('/')
        val episodes = page.select("a[href*=/watch/$slug/]").map { fixUrl(it.attr("href")) }.distinct().map { ep ->
            newEpisode(ep) { episode = ep.substringAfterLast('/').toIntOrNull() }
        }
        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    // The player link comes from a one-time /watch/stream-gate/<token> that only the page's own player
    // opens. So the episode is loaded in CloudStream's WebView (a real browser, nothing faked), the
    // hgcloud server is picked and play pressed, and the host URL the gate leads to is caught.
    // shortcut: hgcloud only; mega/videa/4shared need their own extractors, add them if hgcloud is missing.
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val resolver = WebViewResolver(
            interceptUrl = Regex("""hgcloud\.to/e/"""),
            script = PICK_HGCLOUD,
            timeout = 30_000L,
        )
        val embed = app.get(data, referer = "$mainUrl/", interceptor = resolver).url
        if ("hgcloud" !in embed) return false
        return loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
    }

    companion object {
        // Waits for the server list (loaded by the page from /sources), picks hgcloud, then presses play.
        private const val PICK_HGCLOUD = """
            (function () {
              if (window.__wit) return; window.__wit = 1;
              var tries = 0, t = setInterval(function () {
                if (++tries > 40) return clearInterval(t);
                var s = Array.from(document.querySelectorAll('button')).find(function (b) { return b.textContent.trim() === 'hgcloud'; });
                if (!s) return;
                s.click();
                var p = document.querySelector('[data-testid=player-start]');
                if (p) p.click();
                clearInterval(t);
              }, 500);
            })();
        """
    }
}
