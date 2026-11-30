package com.larozatv

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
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
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/moslslat4.php" to "المسلسلات",
        "$mainUrl/category.php?cat=all_movies_13" to "الأفلام الأجنبية",
        "$mainUrl/category.php?cat=arabic-movies35" to "الأفلام العربية",
        "$mainUrl/newvideos1.php" to "جديد الحلقات"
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
        return doc.select("ul.pm-ul-browse-videos li, div.thumbnail").mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = defaultHeaders).document
        val title = doc.selectFirst("h1")?.text()?.clean()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.clean()
            ?: return null

        val poster = fixUrlNull(
            doc.selectFirst("meta[property=og:image]")?.attr("content")?.clean()
                ?: doc.selectFirst("link[rel=image_src]")?.attr("href")?.clean()
        )

        val plot = doc.selectFirst("[itemprop=description]")?.text()?.clean()
            ?: doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")?.clean()

        val tags = doc.select(".video-tags-wrap a, .video-category-line a").map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val year = Regex("\\b(19|20)\\d{2}\\b")
            .find(title + " " + (plot ?: ""))
            ?.value?.toIntOrNull()

        val recommendations = doc.select("#pm-related div.thumbnail").mapNotNull { it.toSearchResult() }
        val episodes = mutableListOf<Episode>()
        val seasonContainers = doc.select(".SeasonsEpisodes")

        if (seasonContainers.isNotEmpty()) {
            seasonContainers.forEach { container ->
                val seasonNum = container.attr("data-serie").toIntOrNull() ?: 1
                container.select("a[href]").forEach { epLink ->
                    val epHref = fixUrlNull(epLink.attr("href")) ?: return@forEach
                    val epText = epLink.select("em").text().trim()
                    val epNum = epText.toIntOrNull()
                        ?: Regex("\\d+").find(epLink.attr("title"))?.value?.toIntOrNull()

                    episodes.add(
                        newEpisode(epHref) {
                            this.name = epLink.attr("title").clean() ?: "الحلقة $epNum"
                            this.season = seasonNum
                            this.episode = epNum
                        }
                    )
                }
            }
        } else {
            doc.select("select.episodeoption").forEach { select ->
                val seasonNum = Regex("\\d+").find(select.id())?.value?.toIntOrNull() ?: 1
                select.select("option").forEach { opt ->
                    val epVal = opt.attr("value")
                    if (epVal.isNotBlank() && epVal != "select-ep") {
                        val epHref = fixUrlNull(epVal) ?: return@forEach
                        val epNum = Regex("\\d+").find(opt.text())?.value?.toIntOrNull()
                        episodes.add(
                            newEpisode(epHref) {
                                this.name = opt.text().clean()
                                this.season = seasonNum
                                this.episode = epNum
                            }
                        )
                    }
                }
            }
        }

        val distinctEpisodes = episodes.distinctBy { it.data }

        return if (distinctEpisodes.isNotEmpty()) {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, distinctEpisodes) {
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
        // الـ Referer الثابت المطلوب
        val larozaReferer = "$mainUrl/"

        val doc = app.get(data, headers = defaultHeaders).document
        val serverUrls = mutableListOf<String>()

        // 1. جلب السيرفرات من قائمة WatchList
        doc.select(".WatchList li[data-embed-url]").forEach { li ->
            val embedUrl = li.attr("data-embed-url").trim().replace("&amp;", "&")
            fixUrlNull(embedUrl)?.let { serverUrls.add(it) }
        }

        // 2. فحص صفحة play.php إن وُجدت
        val playLink = doc.selectFirst("a.xtgo[href], a[href*=play.php]")?.attr("href")
        if (!playLink.isNullOrBlank()) {
            fixUrlNull(playLink)?.let { fullPlayUrl ->
                val playDoc = app.get(fullPlayUrl, referer = larozaReferer, headers = defaultHeaders).document
                playDoc.select(".WatchList li[data-embed-url]").forEach { li ->
                    val embedUrl = li.attr("data-embed-url").trim().replace("&amp;", "&")
                    fixUrlNull(embedUrl)?.let { serverUrls.add(it) }
                }
                playDoc.select("iframe[src]").forEach { frame ->
                    fixUrlNull(frame.attr("src"))?.let { serverUrls.add(it) }
                }
            }
        }

        // 3. جلب الـ iframes المباشرة في الصفحة
        doc.select("#video-wrapper iframe[src], #Playerholder iframe[src], iframe[src]").forEach { frame ->
            fixUrlNull(frame.attr("src"))?.let { serverUrls.add(it) }
        }

        // 4. جلب embed_url من كود السكربت إن وجد
        Regex("""embed_url\s*:\s*["']([^"']+)["']""").find(doc.html())?.let {
            val u = it.groupValues[1].replace("\\/", "/")
            fixUrlNull(u)?.let { validUrl -> serverUrls.add(validUrl) }
        }

        var found = false
        val cleanServers = serverUrls.distinct().filter { it.startsWith("http") }

        cleanServers.forEach { serverUrl ->
            // تمرير larozaReferer كـ Referer رسمي للـ Extractor
            val extracted = loadExtractor(serverUrl, larozaReferer, subtitleCallback, callback)
            if (extracted) {
                found = true
            } else {
                // محاولة استخراج m3u8 / mp4 مباشرة باستخدام نفس الـ Referer
                if (extractDirect(serverUrl, larozaReferer, callback)) {
                    found = true
                }
            }
        }

        return found
    }

    private suspend fun extractDirect(
        pageUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        preloaded: String? = null
    ): Boolean {
        // إرسال هيدرز صريحة تحتوي على Referer الخاص بـ Laroza
        val requestHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Referer" to referer,
            "Origin" to referer.removeSuffix("/")
        )

        val html = preloaded
            ?: runCatching {
                app.get(pageUrl, headers = requestHeaders).text
            }.getOrNull() ?: return false

        // فحص أي iframe داخلي وتمرير الـ Referer له أيضاً
        val nestedIframes = Regex("""<iframe[^>]+src=["']([^"']+)["']""").findAll(html)
            .map { it.groupValues[1] }
            .filter { it.startsWith("http") && !it.contains("google") }
            .toList()

        for (innerUrl in nestedIframes) {
            if (loadExtractor(innerUrl, referer, {}, callback)) return true
        }

        // البحث عن روابط الفيديو المباشرة
        val links = STREAM_REGEX.findAll(html)
            .map { it.groupValues[1].replace("\\/", "/") }
            .filter { it.startsWith("http") }
            .distinct()
            .toList()

        links.forEach { link ->
            val isM3u8 = link.contains(".m3u8")
            val host = getDomain(pageUrl)
            callback(
                newExtractorLink(
                    source = host,
                    name = "$host " + if (isM3u8) "HLS" else "MP4",
                    url = link,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    // ضبط المشغل على استخدام Referer الخاص بـ laroza
                    this.referer = referer
                    this.quality = getQualityFromName(link)
                    this.headers = mapOf(
                        "Referer" to referer,
                        "Origin" to referer.removeSuffix("/"),
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                    )
                }
            )
        }
        return links.isNotEmpty()
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val linkElem = if (this.tagName() == "a") this else this.selectFirst("a[href]")
        val href = fixUrlNull(linkElem?.attr("href") ?: this.attr("href")) ?: return null

        val title = selectFirst("h3")?.text()?.clean()
            ?: attr("title").clean()
            ?: selectFirst(".caption h3 a")?.text()?.clean()
            ?: selectFirst("img[alt]")?.attr("alt")?.clean()
            ?: return null

        val poster = selectFirst("img")?.let { img ->
            img.attr("data-src").ifBlank { img.attr("src") }.substringBefore(" ")
        }

        val isSeries = href.contains("serie", true) ||
                href.contains("moslslat", true) ||
                title.contains("مسلسل")

        val type = if (isSeries) TvType.TvSeries else TvType.Movie

        return if (isSeries) {
            newTvSeriesSearchResponse(title, href, type) { this.posterUrl = fixUrlNull(poster) }
        } else {
            newMovieSearchResponse(title, href, type) { this.posterUrl = fixUrlNull(poster) }
        }
    }

    private fun getDomain(url: String): String {
        return Regex("""https?://(?:www\.)?([^/]+)""").find(url)?.groupValues?.get(1) ?: name
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotBlank() }
    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")
    private fun originOf(url: String): String = Regex("^(https?://[^/]+)").find(url)?.value ?: url

    companion object {
        private val STREAM_REGEX =
            Regex("""["'](https?:\\?/\\?/[^"'\\s]+?\.(?:m3u8|mp4|mkv|mpd)[^"'\\s]*)["']""")
    }
}
