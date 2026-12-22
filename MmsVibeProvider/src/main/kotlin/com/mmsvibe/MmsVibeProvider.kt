package com.mmsvibe

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MmsVibeProvider : MainAPI() {
    override var mainUrl = "https://mmsvibex.live"
    override var name = "MmsVibe"
    override val supportedTypes = setOf(TvType.NSFW)
    override var lang = "en"
    override val hasMainPage = true

    // হোমপেজের সেকশন: Latest + ক্যাটাগরি, প্রতিটার পেজিনেশন /page/N/
    override val mainPage = mainPageOf(
        "$mainUrl/page/%d/" to "Latest",
        "$mainUrl/category/desi/page/%d/" to "Desi",
        "$mainUrl/category/indian/page/%d/" to "Indian",
        "$mainUrl/category/pakistani/page/%d/" to "Pakistani",
        "$mainUrl/category/bangladesi/page/%d/" to "Bangladesi",
        "$mainUrl/category/nepali/page/%d/" to "Nepali",
        "$mainUrl/category/arab/page/%d/" to "Arab",
        "$mainUrl/category/cam/page/%d/" to "Cam",
        "$mainUrl/category/hidden-cam/page/%d/" to "Hidden Cam",
        "$mainUrl/category/others/page/%d/" to "Others"
    )

    // একটা ভিডিও কার্ড থেকে SearchResponse বানানো
    private fun Element.toSearchResponse(): SearchResponse? {
        val link = selectFirst("a[href]") ?: return null
        val href = link.attr("abs:href").ifBlank { return null }
        val title = selectFirst("span.title")?.text()?.trim()
            ?.ifBlank { null } ?: link.attr("title").trim().ifBlank { return null }
        val poster = attr("data-main-thumb").ifBlank {
            selectFirst("img.video-main-thumb")?.attr("abs:src") ?: ""
        }.ifBlank { null }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster
        }
    }

    private fun Document.toSearchResponses(): List<SearchResponse> =
        select("article.thumb-block.type-post").mapNotNull { it.toSearchResponse() }
            .distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = request.data.format(page)
        val document = app.get(url).document
        val list = document.toSearchResponses()
        return newHomePageResponse(request.name, list, hasNext = list.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val document = app.get("$mainUrl/?s=$encoded&post_type=post").document
        return document.toSearchResponses()
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val title = document.selectFirst("h1.entry-title")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "MmsVibe"
        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
        val recommendations = document.toSearchResponses().filter { it.url != url }
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            posterUrl = poster
            this.recommendations = recommendations
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document
        // পোস্ট পেজের <video><source> থেকেই সরাসরি MP4 লিংক
        val sources = document.select("video source[src]").map { it.attr("abs:src") }
            .filter { it.isNotBlank() }.distinct()
        if (sources.isEmpty()) return false
        sources.forEach { src ->
            callback.invoke(
                newExtractorLink(name, name, src, ExtractorLinkType.VIDEO) {
                    referer = "$mainUrl/"
                    quality = Qualities.Unknown.value
                }
            )
        }
        return true
    }
}
