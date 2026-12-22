package com.mmsgram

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
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import java.net.URLEncoder

class MmsgramProvider : MainAPI() {
    override var mainUrl = "https://mmsgram.forum"
    override var name = "Mmsgram"
    override val supportedTypes = setOf(TvType.NSFW)
    override var lang = "en"
    override val hasMainPage = true

    // হোমপেজের সেকশন: ফোরামের ক্যাটাগরিগুলো, পেজিনেশন ?page=N
    override val mainPage = mainPageOf(
        "$mainUrl/forum/4-desi-new-videos-hd-sd/?page=%d" to "Desi New Videos",
        "$mainUrl/forum/3-desi-videos-and-pics-dvp/?page=%d" to "Desi Videos & Pics",
        "$mainUrl/forum/25-latest-trending-content/?page=%d" to "Trending",
        "$mainUrl/forum/10-desi-new-semi-nude-masked-no-face-videospics/?page=%d" to "Semi Nude / Masked",
        "$mainUrl/forum/11-overseas-desi-videospics/?page=%d" to "Overseas Desi",
        "$mainUrl/forum/12-desi-models-webcam-girls-lust-webmovies/?page=%d" to "Models / Webcam",
        "$mainUrl/forum/6-world-porn-videos/?page=%d" to "World",
        "$mainUrl/forum/14-arab-porn-videos/?page=%d" to "Arab",
        "$mainUrl/forum/7-desi-old-videos-hdsd/?page=%d" to "Desi Old Videos"
    )

    // ফোরাম পেজের টপিক কার্ড থেকে লিস্ট
    private fun Document.toSearchResponses(): List<SearchResponse> {
        return select("div.tthumb_gal_item").mapNotNull { card ->
            val titleLink = card.selectFirst(".tthumb_gal_title a[href]") ?: return@mapNotNull null
            val href = titleLink.attr("abs:href").ifBlank { return@mapNotNull null }
            val title = titleLink.text().trim().ifBlank { return@mapNotNull null }
            val poster = card.selectFirst(".tthumb_gal_item_img img")?.attr("abs:src")
                ?.ifBlank { null }
            newMovieSearchResponse(title, href, TvType.NSFW) {
                posterUrl = poster
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get(request.data.format(page)).document
        val list = document.toSearchResponses()
        return newHomePageResponse(request.name, list, hasNext = list.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val document = app.get("$mainUrl/search/?q=$encoded&type=forums_topic").document
        return document.select(".ipsStreamItem_title a[href]").mapNotNull { link ->
            val href = link.attr("abs:href").substringBefore("?").ifBlank { return@mapNotNull null }
            if (!href.contains("/topic/")) return@mapNotNull null
            val title = link.text().trim().ifBlank { return@mapNotNull null }
            newMovieSearchResponse(title, href, TvType.NSFW)
        }.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val title = document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: "Mmsgram"
        // পোস্টার: og:image, না থাকলে পোস্টের প্রথম ছবি
        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?.ifBlank { null }
            ?: document.selectFirst(".ipsType_richText img[data-src]")?.attr("abs:data-src")
        // এক পোস্টে অনেক ক্লিপ থাকে — প্রতিটা স্ট্রিম লিংক একটা করে "এপিসোড"
        // হিসেবে দেখানো হয়, যাতে আলাদা আলাদা ক্লিপ বেছে প্লে করা যায়।
        // ডাউনলোড হোস্টের লিংক (zip) বাদ, শুধু স্ট্রিম হোস্ট রাখা হয়।
        val streamHosts = listOf(
            "streamfiles", "vidara", "seen.st", "luplay", "stmix", ".mp4"
        )
        val clipLinks = extractVideoLinks(document)
            .filter { link -> streamHosts.any { link.contains(it) } }
        // পোস্টের সব ছবি — CloudStream-এ গ্যালারি নেই, তাই প্রতিটা ক্লিপের
        // থাম্বনেইল হিসেবে একটা করে ছবি বসানো হয়
        val photos = document.select(".ipsType_richText img[data-src]")
            .map { it.attr("abs:data-src") }
            .filter { it.startsWith("http") }
            .distinct()
        val episodes = if (clipLinks.isEmpty()) {
            listOf(newEpisode(url) { name = "Video" })
        } else {
            clipLinks.mapIndexed { index, link ->
                newEpisode(link) {
                    name = "Clip ${index + 1}"
                    episode = index + 1
                    posterUrl = photos.getOrNull(index) ?: poster
                }
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.NSFW, episodes) {
            posterUrl = photos.firstOrNull() ?: poster
            backgroundPosterUrl = photos.getOrNull(1) ?: photos.firstOrNull() ?: poster
            plot = "Clips: ${clipLinks.size} • Photos: ${photos.size}"
        }
    }

    private fun extractVideoLinks(document: Document): List<String> {
        // ছবির হোস্ট আর সোশ্যাল লিংক বাদ, বাকি বাইরের লিংকই ভিডিও লিংক
        val skipHosts = listOf(
            "ibb.co", "imgbb.com", "imagetwist.com", "pixhost", "facebook.com",
            "twitter.com", "reddit.com", "linkedin.com", "pinterest.com",
            "mmsgram.forum", "mmsgram.com"
        )
        return document.select(".ipsType_richText a[href]")
            .map { it.attr("abs:href") }
            .filter { it.startsWith("http") }
            .filter { link -> skipHosts.none { link.contains(it) } }
            .distinct()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // data হয় একটা ক্লিপের লিংক, নয়তো পুরো টপিকের URL (ফলব্যাক)
        val links = if (data.contains("/topic/")) {
            extractVideoLinks(app.get(data).document)
        } else {
            listOf(data)
        }
        if (links.isEmpty()) return false

        var found = false
        // স্ট্রিম লিংক আগে, ডাউনলোড লিংক পরে — সরাসরি mp4 সবার আগে
        val sorted = links.sortedBy { link ->
            when {
                link.contains(".mp4") -> 0
                link.contains("stream") || link.contains("vidara") ||
                    link.contains("stmix") || link.contains("luplay") -> 1
                else -> 2
            }
        }
        for (link in sorted.take(6)) {
            if (link.contains(".mp4")) {
                callback.invoke(
                    newExtractorLink(name, name, link, ExtractorLinkType.VIDEO) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
                found = true
            } else if (loadExtractor(link, subtitleCallback, callback)) {
                found = true
            } else if (resolveWithWebView(link, callback)) {
                // বিল্ট-ইন এক্সট্র্যাক্টর চেনে না এমন হোস্ট: WebView-তে পেজ খুলে
                // প্লেয়ারের আসল mp4/m3u8 রিকোয়েস্টটা ধরা হয়
                found = true
            }
            if (found) break
        }
        return found
    }

    private suspend fun resolveWithWebView(
        link: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val videoRegex = Regex("""\.(mp4|m3u8)(\?|$)""")
            val resolver = WebViewResolver(
                interceptUrl = videoRegex,
                additionalUrls = listOf(videoRegex),
                useOkhttp = false,
                timeout = 25_000L,
                // কিছু হোস্টে প্লে বাটনে ক্লিক না করলে ভিডিও লোড হয় না
                script = "setInterval(function(){var b=document.querySelector('.xvs-ph__play, .play-button, #play, .vjs-big-play-button'); if(b) b.click();}, 1500);"
            )
            val (request, additional) = resolver.resolveUsingWebView(link, referer = "$mainUrl/")
            val urls = listOfNotNull(request?.url?.toString()) +
                additional.map { it.url.toString() }
            val videoUrls = urls.filter { it.contains(".mp4") || it.contains(".m3u8") }
                .distinct()
            videoUrls.forEach { videoUrl ->
                callback.invoke(
                    newExtractorLink(
                        name, name, videoUrl,
                        if (videoUrl.contains(".m3u8")) ExtractorLinkType.M3U8
                        else ExtractorLinkType.VIDEO
                    ) {
                        referer = link
                        quality = Qualities.Unknown.value
                    }
                )
            }
            videoUrls.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }
}
