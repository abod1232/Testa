package com.larozatv

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.nodes.Element
import java.net.URLEncoder

class LarozaTvProvider : MainAPI() {
    override var mainUrl = "https://laroza-tv.xyz"
    override var name = "LarozaTv"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val defaultHeaders = mapOf(
        "Referer" to "$mainUrl/",
        "x-svc-source" to "__V3_HOST_APP__",
        "x-app-n" to "__V3_HOST_APP__",
        "X-Fc-Time" to "62401",
        "X-Fc" to "73d219935ae8186d1b5a73c3681cab18f68821dea34b16ec9ec7c7223cb6932a",
        "X-Lang" to "ar",
        "X-Uuid" to "90c8b173-7f93-7002-265d-d4f80be1e738",
        "x-auth" to "undefined",
        "x-language" to "ar"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/moslslat4.php" to "Moslslat4.php",
        "$mainUrl/home.24" to "Home.24"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data
            else request.data + (if (request.data.contains("?")) "&" else "?") + "page=$page"
        val doc = app.get(url, headers = defaultHeaders).document
        val items = doc.select("div.thumbnail").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/search.php?keywords=${query.enc()}", headers = defaultHeaders).document
        return doc.select("ul.pm-ul-browse-videos.list-unstyled > li").mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = defaultHeaders).document
        val title = doc.selectFirst("h1")?.text().clean()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content").clean()
            ?: return null
        val poster = fixUrlNull(
            doc.selectFirst("meta[property=og:image]")?.attr("content").clean()
            ?: doc.selectFirst("[itemprop=image]")?.let { it.attr("data-src").ifBlank { it.attr("src") } }.clean()
        )
        val plot = doc.selectFirst("[itemprop=description]")?.text().clean()
            ?: doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content").clean()
        val tags = doc.select("[class*=categor] a").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
        val year = Regex("\\b(19|20)\\d{2}\\b")
            .find(doc.select("[class*=year], [class*=date], [class*=meta], [class*=info]").text())
            ?.value?.toIntOrNull()
        val recommendations = doc.select("div.thumbnail").mapNotNull { it.toSearchResult() }.filter { it.url != url }
        val episodes = doc.select("ul.pagination.pagination-sm > li a").mapIndexedNotNull { index, el ->
            val href = fixUrlNull(el.attr("href")) ?: return@mapIndexedNotNull null
            val label = el.text().trim()
            newEpisode(href).apply {
                this.name = label.takeIf { it.isNotBlank() }
                this.episode = Regex("(?i)(?:ep(?:isode)?\\.?\\s*)?(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
                    ?: (index + 1)
            }
        }.distinctBy { it.data }

        return if (episodes.isNotEmpty()) {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
                this.year = year
                this.recommendations = recommendations
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
                this.year = year
                this.recommendations = recommendations
            }
        }
    }
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = defaultHeaders).document
        var found = false
        doc.select("iframe[src], iframe[data-src]").forEach { frame ->
            val link = fixUrlNull(frame.attr("data-src").ifBlank { frame.attr("src") }) ?: return@forEach
            if (!link.startsWith("http")) return@forEach
            if (loadExtractor(link, data, subtitleCallback, callback) || extractDirect(link, data, callback)) found = true
        }
        if (!found) found = extractDirect(data, "$mainUrl/", callback, doc.html())
        return found
    }
    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(attr("href").ifBlank { selectFirst("a[href]")?.attr("href") ?: "" }) ?: return null
        val title = selectFirst("h3")?.text().clean()
            ?: attr("title").clean()
            ?: selectFirst("h2, h3, h4, .title, [class*=title]")?.text().clean()
            ?: selectFirst("img[alt]")?.attr("alt").clean()
            ?: return null
        val poster = selectFirst("img")?.let { img ->
            img.attr("src").ifBlank { img.attr("data-src") }.substringBefore(" ")
        }
        val type = when {
            href.contains("anime", true) -> TvType.Anime
            Regex("/(tv|series|show|drama)", RegexOption.IGNORE_CASE).containsMatchIn(href) -> TvType.TvSeries
            else -> TvType.Movie
        }
        return newMovieSearchResponse(title, href, type) { this.posterUrl = fixUrlNull(poster) }
    }

    /** Finds .m3u8 / .mp4 URLs in a page (or the given HTML) and reports them as links. */
    private suspend fun extractDirect(
        pageUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        preloaded: String? = null
    ): Boolean {
        val html = preloaded
            ?: runCatching { app.get(pageUrl, referer = referer, headers = defaultHeaders).text }.getOrNull()
            ?: return false
        val links = STREAM_REGEX.findAll(html)
            .map { it.groupValues[1].replace("\\/", "/") }
            .filter { it.startsWith("http") }
            .distinct()
            .toList()
        links.forEach { link ->
            val isM3u8 = link.contains(".m3u8")
            callback(
                newExtractorLink(
                    source = name,
                    name = if (isM3u8) "$name HLS" else "$name Video",
                    url = link,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = originOf(pageUrl) + "/" // captured Referer was https://mp5.okhd.site/
                    this.quality = getQualityFromName(link)
                    this.headers = mapOf("Origin" to originOf(pageUrl))
                }
            )
        }
        return links.isNotEmpty()
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotBlank() }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

    private fun originOf(url: String): String = Regex("^(https?://[^/]+)").find(url)?.value ?: url

    companion object {
        private val STREAM_REGEX =
            Regex("[\"'](https?:\\\\?/\\\\?/[^\"'\\s]+?\\.(?:m3u8|mp4|mkv|mpd)[^\"'\\s]*)[\"']")
    }
}
