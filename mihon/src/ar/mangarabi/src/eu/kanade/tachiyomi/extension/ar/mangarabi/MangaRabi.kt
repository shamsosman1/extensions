package eu.kanade.tachiyomi.extension.ar.mangarabi

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.parseAs
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.OffsetDateTime

// mangarabi.com (Next.js front) reads everything from a public JSON API; checked 2026-11-30.
@Source
abstract class MangaRabi : KeiSource() {
    private val api = "https://api.mangarabi.com/api/v1"

    override suspend fun getPopularManga(page: Int) = series("$api/series?sort=popular&per_page=24&page=$page")

    override suspend fun getLatestUpdates(page: Int) = series("$api/series?sort=latest&per_page=24&page=$page")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).addQueryParameter("page", page.toString()).build()
        return series(url.toString())
    }

    private suspend fun series(url: String): MangasPage {
        val res = client.get(url, Fetch.XHR).parseAs<Data<List<SeriesDto>>>()
        val p = res.meta?.pagination
        return MangasPage(res.data.map { it.toSManga() }, p != null && p.current < p.last)
    }

    private fun SeriesDto.toSManga() = SManga.create().apply {
        url = "/manga/$slug"
        title = this@toSManga.title
        thumbnail_url = cover
        description = this@toSManga.description ?: synopsis
        genre = (listOfNotNull(type) + genres.map { it.name }).joinToString()
        status = when (this@toSManga.status) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            "cancelled", "dropped" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val slug = url.pathSegments.takeIf { it.size >= 2 && it[0] == "manga" }?.get(1) ?: return null
        return client.get("$api/series/$slug", Fetch.XHR).parseAs<Data<SeriesDto>>().data.toSManga()
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = manga.url.substringAfterLast('/')
        val details = if (fetchDetails) client.get("$api/series/$slug", Fetch.XHR).parseAs<Data<SeriesDto>>().data.toSManga() else manga
        if (!fetchChapters) return SMangaUpdate(details, chapters)
        val list = mutableListOf<SChapter>()
        var page = 1
        do {
            val res = client.get("$api/series/$slug/chapters?per_page=100&page=$page", Fetch.XHR).parseAs<Data<List<ChapterDto>>>()
            res.data.filter { !it.premium && !it.placeholder }.mapTo(list) { c ->
                SChapter.create().apply {
                    url = "/read/$slug/${c.slug}"
                    name = "الفصل ${c.number}" + (c.title?.takeIf { it.isNotBlank() }?.let { " - $it" } ?: "")
                    chapter_number = c.number.toFloatOrNull() ?: -1f
                    date_upload = c.publishedAt?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0L
                }
            }
            val p = res.meta?.pagination
            page++
        } while (p != null && p.current < p.last)
        return SMangaUpdate(details, list)
    }

    // The reader page is server-rendered with signed reader-cdn links, one per page (plus preload repeats).
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val html = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).use { it.body.string() }
        return PAGE_REGEX.findAll(html).map { it.value.replace("\u0026", "&").replace("&amp;", "&") }
            .distinctBy { it.substringBefore('?') }
            .mapIndexed { i, url -> Page(i, imageUrl = url) }.toList()
    }

    // Mihon showed HTTP 403 for these images with browser-style image headers; plain requests get 200.
    override val imageFetch get() = Fetch.NONE

    override fun Headers.Builder.configureHeaders() = set("Referer", "$baseUrl/")

    companion object {
        private val PAGE_REGEX = Regex("""https://reader-cdn\.mangarabi\.com/reader/[^"'\\s]+""")
    }
}
