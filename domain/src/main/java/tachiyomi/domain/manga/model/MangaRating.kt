package tachiyomi.domain.manga.model

import kotlinx.serialization.Serializable

/**
 * A source's rating of a manga: [score] from 0 to 100 and, when the source gives it, the number of [votes] behind it.
 */
@Serializable
data class MangaRating(val score: Int, val votes: Int? = null)
