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
        // পোস্টের গঠন: প্রথমে ডাউনলোড হোস্ট (zip, প্লে হয় না — বাদ),
        // তারপর প্রতিটা স্ট্রিম হোস্টে ক্লিপগুলো পরপর। তাই হোস্ট অনুযায়ী
        // ভাগ করে একই নম্বরের ক্লিপগুলো এক এপিসোডে সার্ভার সোর্স হিসেবে
        // রাখা হয় — একটা সার্ভার ফেল করলে প্লেয়ার পরেরটায় যাবে।
        val downloadHosts = listOf(
            "torupload", "upfiles", "myupload", "frdl", "dropxprime"
        )
        val streamLinks = extractVideoLinks(document)
            .filter { link -> downloadHosts.none { link.contains(it) } }
        val byHost = streamLinks.groupBy {
            it.substringAfter("://").substringBefore("/")
        }
        val clipCount = byHost.values.maxOfOrNull { it.size } ?: 0
        // প্রতিটা ক্লিপের সোর্স লিংকগুলো, Vidara আগে (সরাসরি API, দ্রুত)
        val clipSources: List<List<String>> = (0 until clipCount).map { index ->
            byHost.values.mapNotNull { it.getOrNull(index) }
                .sortedBy { if (it.contains("vidara")) 0 else 1 }
        }
        val clipTitles = clipSources.map { sources ->
            sources.firstOrNull()?.let { fetchClipTitle(it) }
        }
        // পোস্টের সব ছবি — CloudStream-এ গ্যালারি নেই, তাই প্রতিটা ক্লিপের
        // থাম্বনেইল হিসেবে একটা করে ছবি বসানো হয়
        val photos = document.select(".ipsType_richText img[data-src]")
            .map { it.attr("abs:data-src") }
            .filter { it.startsWith("http") }
            .distinct()
        val episodes = if (clipSources.isEmpty()) {
            listOf(newEpisode(url) { name = "Video" })
        } else {
            clipSources.mapIndexed { index, sources ->
                // সব সার্ভার লিংক একসাথে পাঠানো হয়, loadLinks একে একে চেষ্টা করে
                newEpisode(sources.joinToString("\n")) {
                    name = clipTitles[index] ?: "Clip ${index + 1}"
                    episode = index + 1
                    posterUrl = photos.getOrNull(index) ?: poster
                }
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.NSFW, episodes) {
            posterUrl = photos.firstOrNull() ?: poster
            backgroundPosterUrl = photos.getOrNull(1) ?: photos.firstOrNull() ?: poster
            plot = "Clips: ${clipSources.size} • Photos: ${photos.size}"
        }
    }

    // হোস্ট পেজ থেকে ভিডিওর আসল টাইটেল আনা হয়, সামনে হোস্টের নামসহ
    private suspend fun fetchClipTitle(link: String): String? {
        val host = link.substringAfter("://").substringBefore("/")
            .removePrefix("www.").removePrefix("d.")
        val hostName = host.substringBefore(".").replaceFirstChar { it.uppercase() }
        return try {
            val doc = app.get(link).document
            val rawTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?: doc.title()
            val cleanTitle = rawTitle
                .removePrefix("Watch ")
                .substringBefore(" | ")
                .substringBefore(" - LuluStream")
                .trim()
            if (cleanTitle.isBlank() || cleanTitle.equals(host, true)) {
                hostName
            } else {
                cleanTitle
            }
        } catch (e: Exception) {
            hostName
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
        // data হয় একটা ক্লিপের সব সার্ভার লিংক (প্রতি লাইনে একটা),
        // নয়তো পুরো টপিকের URL (ফলব্যাক)
        val links = if (data.contains("/topic/")) {
            extractVideoLinks(app.get(data).document)
        } else {
            data.lines().map { it.trim() }.filter { it.startsWith("http") }
        }
        if (links.isEmpty()) return false

        var found = false
        // সব সার্ভার সোর্স হিসেবে যোগ করা হয় — প্লেয়ার একটা ফেল করলে
        // অটো পরের সার্ভারে যায়। Vidara আগে (দ্রুত), বাকিগুলো পরে।
        val sorted = links.sortedBy { link ->
            when {
                link.contains("vidara") -> 0
                link.contains(".mp4") -> 1
                else -> 2
            }
        }
        for (link in sorted.take(6)) {
            if (link.contains(".mp4")) {
                callback.invoke(
                    newExtractorLink(name, hostLabel(link), link, ExtractorLinkType.VIDEO) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
                found = true
            } else if (link.contains("vidara") && extractVidara(link, callback)) {
                found = true
            } else if (link.contains("streamfile") && extractStreamfiles(link, callback)) {
                found = true
            } else if (loadExtractor(link, subtitleCallback, callback)) {
                found = true
            } else if (resolveWithWebView(link, callback)) {
                // বিল্ট-ইন এক্সট্র্যাক্টর চেনে না এমন হোস্ট: WebView-তে পেজ খুলে
                // প্লেয়ারের আসল mp4/m3u8 রিকোয়েস্টটা ধরা হয়
                found = true
            }
        }
        return found
    }

    // Streamfiles: প্লে বাটনে ক্লিক করলে পেজ /dl-এ POST করে packed JS ফেরত
    // দেয়, তার ভেতরেই আসল m3u8 লিংক থাকে (আমার সাইডে টেস্ট করে যাচাই করা)।
    // WebView দিয়ে এটা ধরা পড়ছিল না বলেই "No link found" আসত।
    private suspend fun extractStreamfiles(
        link: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val fileCode = link.substringAfterLast("/").substringBefore(".")
            val response = app.post(
                "https://streamfile.net/dl",
                headers = mapOf(
                    "Referer" to "https://streamfile.net/$fileCode.html",
                    "Origin" to "https://streamfile.net",
                    "X-Requested-With" to "XMLHttpRequest"
                ),
                data = mapOf(
                    "op" to "play",
                    "file_code" to fileCode,
                    "embed" to "0",
                    "u" to "/$fileCode.html",
                    "ref" to ""
                )
            ).text
            val js = org.json.JSONObject(response).optString("js")
            val unpacked = unpackJs(js) ?: return false
            val m3u8 = Regex("""https?://[^\s'"\\]+\.m3u8[^\s'"\\]*""")
                .find(unpacked)?.value ?: return false
            callback.invoke(
                newExtractorLink(name, "Streamfiles", m3u8, ExtractorLinkType.M3U8) {
                    referer = "https://streamfile.net/"
                    quality = Qualities.Unknown.value
                }
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    // Dean Edwards packer (eval(function(p,a,c,k,e,d)...)) আনপ্যাক করা হয়
    private fun unpackJs(js: String): String? {
        val match = Regex("""\('(.*)',(\d+),(\d+),'(.*)'\.split""", RegexOption.DOT_MATCHES_ALL)
            .find(js) ?: return null
        var payload = match.groupValues[1]
        val radix = match.groupValues[2].toInt()
        val count = match.groupValues[3].toInt()
        val words = match.groupValues[4].split("|")
        for (i in count - 1 downTo 0) {
            val word = words.getOrNull(i).orEmpty()
            if (word.isNotEmpty()) {
                payload = payload.replace(
                    Regex("\\b" + i.toString(radix) + "\\b"), word
                )
            }
        }
        return payload
    }

    // Vidara: পেজের iframe থেকে filecode নিয়ে /api/stream-এ POST করলে
    // সরাসরি m3u8 লিংক পাওয়া যায় (আমার সাইডে টেস্ট করে যাচাই করা)
    private suspend fun extractVidara(
        link: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val iframe = app.get(link).document
                .selectFirst("iframe[src]")?.attr("abs:src") ?: return false
            val fileCode = iframe.trimEnd('/').substringAfterLast('/')
            val apiHost = iframe.substringAfter("://").substringBefore("/")
            val response = app.post(
                "https://$apiHost/api/stream",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Referer" to iframe,
                    "Origin" to "https://$apiHost"
                ),
                json = mapOf(
                    "filecode" to fileCode,
                    "device" to "mobile",
                    "codecs" to listOf("avc", "hevc")
                )
            ).text
            val streamingUrl = Regex(""""streaming_url"\s*:\s*"([^"]+)"""")
                .find(response)?.groupValues?.get(1)?.replace("\\/", "/")
                ?: return false
            callback.invoke(
                newExtractorLink(name, "Vidara", streamingUrl, ExtractorLinkType.M3U8) {
                    referer = iframe
                    quality = Qualities.Unknown.value
                }
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun hostLabel(link: String): String =
        link.substringAfter("://").substringBefore("/")
            .removePrefix("www.").removePrefix("d.")
            .substringBefore(".").replaceFirstChar { it.uppercase() }

    private suspend fun resolveWithWebView(
        link: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val videoRegex = Regex("""(\.(mp4|m3u8)(\?|$)|master\.txt|/hls/|videoplayback)""")
            val resolver = WebViewResolver(
                interceptUrl = videoRegex,
                additionalUrls = listOf(videoRegex),
                useOkhttp = false,
                timeout = 40_000L,
                // কিছু হোস্টে প্লে বাটনে ক্লিক না করলে ভিডিও লোড হয় না
                script = "setInterval(function(){var b=document.querySelector('.xvs-ph__play, .play-button, #play, .vjs-big-play-button, .jw-icon-display, video'); if(b) b.click();}, 1500);"
            )
            val (request, additional) = resolver.resolveUsingWebView(link, referer = "$mainUrl/")
            val urls = listOfNotNull(request?.url?.toString()) +
                additional.map { it.url.toString() }
            val videoUrls = urls.filter {
                it.contains(".mp4") || it.contains(".m3u8") ||
                    it.contains("master.txt") || it.contains("/hls/")
            }.distinct()
            videoUrls.forEach { videoUrl ->
                callback.invoke(
                    newExtractorLink(
                        name, hostLabel(link), videoUrl,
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
