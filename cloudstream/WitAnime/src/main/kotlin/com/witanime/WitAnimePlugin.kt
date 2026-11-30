package com.witanime

import android.content.Context
import com.lagradost.cloudstream3.extractors.StreamWishExtractor
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class WitAnimePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(WitAnime())
        registerExtractorAPI(HgCloud())
    }
}

// hgcloud.to is a StreamWish-family host (packed jwplayer + HLS), redirecting to rotating mirror domains.
class HgCloud : StreamWishExtractor() {
    override val name = "HgCloud"
    override val mainUrl = "https://hgcloud.to"
}
