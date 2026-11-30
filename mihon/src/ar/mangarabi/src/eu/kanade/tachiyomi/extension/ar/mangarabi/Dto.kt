package eu.kanade.tachiyomi.extension.ar.mangarabi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class Data<T>(val data: T, val meta: Meta? = null)

@Serializable
class Meta(val pagination: Pagination? = null)

@Serializable
class Pagination(@SerialName("current_page") val current: Int, @SerialName("last_page") val last: Int)

@Serializable
class SeriesDto(
    val slug: String,
    val title: String,
    val type: String? = null,
    val status: String? = null,
    val description: String? = null,
    val synopsis: String? = null,
    @SerialName("cover_url") val cover: String? = null,
    val genres: List<GenreDto> = emptyList(),
)

@Serializable
class GenreDto(val name: String)

@Serializable
class ChapterDto(
    val number: String,
    val slug: String,
    val title: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("is_premium") val premium: Boolean = false,
    @SerialName("is_placeholder") val placeholder: Boolean = false,
)

@Serializable
class PageDto(val page: Int, val url: String)

@Serializable
class AccessDto(val pages: List<PageDto>)
