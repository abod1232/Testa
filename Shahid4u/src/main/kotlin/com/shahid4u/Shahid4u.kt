package com.shahid4u

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import org.jsoup.nodes.Element
import android.util.Log
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.network.CloudflareKiller
import okhttp3.Interceptor
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class Shahid4u : MainAPI() {
    override var mainUrl = "https://shahheed4u.co/"
    override var name = "Shahid4u1"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val logTag = "Shahid4uProvider"
    private var resolvedReferer: String? = null

    private data class Server(
        @JsonProperty("name") val name: String,
        @JsonProperty("url") val url: String
    )
    companion object {
        private val requestTimestamps = mutableListOf<Long>()
        private const val WINDOW_DURATION_MS = 15000L // 15 ثانية بالضبط
        private const val MAX_REQUESTS_IN_WINDOW = 5  // الحد الأقصى 5 طلبات في النافذة
    }

    private data class PlayerResponse(
        @JsonProperty("player_url") val playerUrl: String?
    )
    private val TRANSPARENT_PNG_DATA_URI =
        "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR4nGMAAQAABQABDQottAAAAABJRU5ErkJggg=="
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 50L
    override var sequentialMainPageScrollDelay = 50L

    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val cfInterceptor: Interceptor get() = cloudflareKiller
    private fun encodeUri(url: String): String {
        return try {
            url.toCharArray().joinToString("") { char ->
                if (char.code <= 127) char.toString() else URLEncoder.encode(
                    char.toString(),
                    "UTF-8"
                )
            }
        } catch (e: Exception) {
            mainUrl
        }
    }

    private fun buildBrowserHeaders(referer: String? = null): Map<String, String> {
        val ref = referer ?: resolvedReferer ?: mainUrl
        val safeRef = encodeUri(ref) // <-- تنظيف الرابط هنا

        return mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
            "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
            "Referer" to safeRef, // <-- استخدام الرابط الآمن
            "Connection" to "keep-alive",
            "Upgrade-Insecure-Requests" to "1",
            "Sec-Fetch-Site" to "same-origin",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Dest" to "document"
        )
    }

    private fun posterheader(referer: String? = null): Map<String, String> {
        val ref = referer ?: resolvedReferer ?: mainUrl
        val safeRef = encodeUri(ref) // <-- تنظيف الرابط هنا

        return mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
            "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
            "Referer" to safeRef, // <-- استخدام الرابط الآمن
            "Connection" to "keep-alive",
            "Upgrade-Insecure-Requests" to "1",
            "Sec-Fetch-Site" to "same-origin",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Dest" to "document"
        )
    }

    private fun buildMergedHeaders(url: String, referer: String? = null): Map<String, String> {
        val base = buildBrowserHeaders(referer).toMutableMap()

        return try {
            val cloudHeaders = cloudflareKiller.getCookieHeaders(url).toMultimap()
                .mapValues { entry -> entry.value.joinToString("; ") }
            base.putAll(cloudHeaders)
            base
        } catch (e: Exception) {
            Log.w(logTag, "buildMergedHeaders -> failed to get cloudflare headers: ${e.message}")
            base
        }
    }

    private fun makeAbsoluteUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val p = url.trim()
        return when {
            p.startsWith("http://", true) || p.startsWith("https://", true) -> p
            p.startsWith("//") -> "https:$p"
            p.startsWith("/") -> mainUrl.trimEnd('/') + p
            else -> {
                mainUrl + p
            }
        }
    }

    private suspend fun httpGet(
    url: String,
    referer: String? = null
): org.jsoup.nodes.Document {

    val headers = buildMergedHeaders(url, referer)
    val safeRef = encodeUri(referer ?: mainUrl)

    val response = app.get(
        url,
        referer = safeRef,
        headers = headers,
        interceptor = cfInterceptor
    )

    val finalUrl = response.url

    try {
        val requestedUri = URI(url)
        val finalUri = URI(finalUrl)
        val currentMainUri = URI(mainUrl)

        val requestedHost = requestedUri.host
        val finalHost = finalUri.host
        val mainHost = currentMainUri.host

    
        if (
            !requestedHost.isNullOrBlank() &&
            !finalHost.isNullOrBlank() &&
            !mainHost.isNullOrBlank() &&
            requestedHost.equals(mainHost, ignoreCase = true) &&
            !finalHost.equals(requestedHost, ignoreCase = true)
        ) {
            val newMainUrl = "${finalUri.scheme}://${finalUri.authority}/"

            mainUrl = newMainUrl

            Log.d(
                logTag,
                "mainUrl changed بسبب redirect: $mainUrl"
            )
        }

    } catch (e: Exception) {
        Log.w(
            logTag,
            "Failed to process redirect: ${e.message}"
        )
    }

    return response.document
}

    private fun parseCard(element: Element): SearchResponse? {
        val linkElement = element.selectFirst("a.show.card, a.glide_post, a")
        if (linkElement == null) return null

        val href = linkElement.attr("href").ifBlank { linkElement.absUrl("href") }

        val mainTitle = element.selectFirst("p.title")?.text()?.trim()
        val description = element.selectFirst("p.description")?.text()?.trim()
        val title = if (!mainTitle.isNullOrBlank()) {
            if (!description.isNullOrBlank()) "$mainTitle - $description" else mainTitle
        } else {
            element.selectFirst("div.card-content")?.text()?.trim()
                ?: element.selectFirst("h3")?.text()?.trim()
        }
        if (title.isNullOrBlank()) return null

        val posterStyle = linkElement.attr("style")
        var posterUrl = Regex("""url\(['"]?(.*?)['"]?\)""").find(posterStyle)?.groupValues?.get(1)
        if (posterUrl.isNullOrBlank()) posterUrl = element.selectFirst("img")?.attr("data-src")
        if (posterUrl.isNullOrBlank()) posterUrl = element.selectFirst("img")?.attr("src")
        posterUrl = makeAbsoluteUrl(posterUrl) ?: TRANSPARENT_PNG_DATA_URI

        val isTvSeries =
            element.selectFirst(".ep_num, .الحلقة") != null || href.contains("/episode/")

        return if (isTvSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
                this.posterHeaders = posterheader()
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
                this.posterHeaders = posterheader()
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data.isNotEmpty()) {
            val categoryUrl = "${request.data}?page=$page"
            val document = httpGet(categoryUrl, referer = mainUrl)
            val items = document.select("div.shows-container.row div[class*=col-]").mapNotNull {
                parseCard(it)
            }
            val hasNext =
                document.selectFirst("ul.pagination li.page-item.active + li.page-item a") != null
            return newHomePageResponse(request.name, items, hasNext)
        }

        if (page > 1) return newHomePageResponse(emptyList())

        val homePageList = mutableListOf<HomePageList>()
        val document = httpGet(mainUrl, referer = mainUrl)

        try {
            val sliderItems =
                document.select("div.glide li.glide__slide:not(.glide__slide--clone)").mapNotNull {
                    parseCard(it)
                }
            if (sliderItems.isNotEmpty()) {
                homePageList.add(HomePageList("أبرز العروض", sliderItems))
            }
        } catch (e: Exception) {
            Log.e(logTag, "Error parsing slider items: ${e.message}")
        }

        val categories = listOf(
            "مسلسلات أجنبي" to "${mainUrl}category/مسلسلات-اجنبي",
        )

        for ((title, url) in categories) {
            try {
                val doc = httpGet(url, referer = mainUrl)
                val items =
                    doc.select("div.shows-container.row div[class*=col-]").take(40).mapNotNull {
                        parseCard(it)
                    }
                if (items.isNotEmpty()) homePageList.add(HomePageList(title, items, true))
            } catch (e: Exception) {
                Log.e(logTag, "Failed to load category '$title': ${e.message}")
            }
        }

        return newHomePageResponse(homePageList)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "${mainUrl}search?s=$encoded"

        return try {
            val document = httpGet(searchUrl, referer = mainUrl)
            val resultItems = document.select("div.shows-container.row div[class*=col-]")

            if (resultItems.isEmpty()) return emptyList()

            resultItems.mapIndexedNotNull { index, element ->
                try {
                    parseCard(element)
                } catch (e: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = httpGet(url)

        val title = document.selectFirst("span.title")?.text()?.trim() ?: "غير متوفر"

        val poster = document.selectFirst("div.poster-side img")?.attr("src")
            ?: document.selectFirst("meta[property='og:image']")?.attr("content")

        val plot = document.selectFirst("span.description")?.text()?.trim()

        val tags = document
            .select("div.qualities span.q-tag a")
            .map { it.text() }

        val seasons = document.select(
            "div.w-100.bg-main.rounded.my-4 a.epss[href*='/season/']"
        )

        val episodes = ArrayList<Episode>()

        if (seasons.isNotEmpty()) {
            val batchSize = 5           // 5 طلبات كحد أقصى صارم بالتوازي
            val delayDuration = 15000L   // 15 ثانية بالضبط
            val seasonBatches = seasons.chunked(batchSize)

            seasonBatches.forEachIndexed { index, batch ->
                Log.d(logTag, "🚀 إرسال الدفعة ${index + 1}/${seasonBatches.size} بالتوازي (العدد: ${batch.size} مواسم)...")
                batch.amap { seasonElement ->
                    val seasonUrl = seasonElement.attr("href")
                    val seasonText = seasonElement.text().trim()

                    val seasonNumber = Regex("""الموسم\s*(\d+)""")
                        .find(seasonText)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                        ?: Regex("""\d+""").find(seasonText)?.value?.toIntOrNull()

                    try {
                        val seasonDoc = httpGet(seasonUrl, referer = url)

                        val seasonEps = seasonDoc
                            .select("div.w-100.bg-main.rounded.my-4 a.epss:not([href*='/season/'])")
                            .mapNotNull { episodeElement ->
                                val epName = episodeElement.text().trim()
                                val epUrl = episodeElement.attr("href")
                                val episodeNumber = Regex("""\d+""").find(epName)?.value?.toIntOrNull()

                                newEpisode(epUrl) {
                                    this.name = epName
                                    this.episode = episodeNumber
                                    this.season = seasonNumber
                                    this.posterUrl = poster
                                }
                            }

                        synchronized(episodes) {
                            episodes.addAll(seasonEps)
                        }

                    } catch (e: Exception) {
                        Log.e(logTag, "Failed to load season $seasonUrl: ${e.message}")
                    }
                }
                if (index < seasonBatches.size - 1) {
                    Log.d(logTag, "⏳ تم إرسال 5 طلبات.. انتظار 15 ثانية قبل إرسال باقي المواسم...")
                    kotlinx.coroutines.delay(delayDuration)
                }
            }

        } else {
            document
                .select("div.w-100.bg-main.rounded.my-4 a.epss:not([href*='/season/'])")
                .forEach { episodeElement ->
                    val epName = episodeElement.text().trim()
                    val epUrl = episodeElement.attr("href")
                    val episodeNumber = Regex("""\d+""").find(epName)?.value?.toIntOrNull()

                    episodes.add(
                        newEpisode(epUrl) {
                            this.name = epName
                            this.episode = episodeNumber
                            this.season = 1
                            this.posterUrl = poster
                        }
                    )
                }
        }

        val sortedEpisodes = episodes.sortedWith(
            compareBy(
                { it.season ?: 0 },
                { it.episode ?: 0 }
            )
        )

        return if (sortedEpisodes.isNotEmpty()) {
            newTvSeriesLoadResponse(
                title,
                url,
                TvType.TvSeries,
                sortedEpisodes
            ) {
                this.posterUrl = poster
                this.posterHeaders = posterheader()
                this.plot = plot
                this.tags = tags
            }
        } else {
            newMovieLoadResponse(
                title,
                url,
                TvType.Movie,
                url
            ) {
                this.posterUrl = poster
                this.posterHeaders = posterheader()
                this.plot = plot
                this.tags = tags
            }
        }
    }
    private fun isHiddenOrTrapElement(el: Element): Boolean {
        if (el.hasAttr("data-honeytoken") || el.hasAttr("hidden")) return true
        if (el.attr("aria-hidden").equals("true", ignoreCase = true)) return true
        if (el.attr("tabindex").trim() == "-1") return true
        val style = el.attr("style").lowercase().replace(" ", "")
        return style.contains("display:none") ||
            style.contains("visibility:hidden") ||
            style.contains("opacity:0") ||
            el.hasClass("hidden") ||
            el.hasClass("d-none")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = coroutineScope {
        try {
            val rawWatchUrl = data
                .replace("/film/", "/watch/")
                .replace("/episode/", "/watch/")
                .replace("/download/", "/watch/")
                .replace("/season/", "/watch/")
            val watchUrl = encodeUri(makeAbsoluteUrl(rawWatchUrl) ?: rawWatchUrl)

            val ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36"
            val watchHeaders = mapOf(
                "User-Agent" to ua,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "ar-IQ,ar;q=0.9,en-US;q=0.8,en;q=0.7",
                "Upgrade-Insecure-Requests" to "1"
            )

            val allSeenLinks = java.util.Collections.synchronizedSet(mutableSetOf<String>())
            val rawCandidates = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())

            fun addCandidate(raw: String?, name: String?) {
                if (raw.isNullOrBlank()) return
                val cleanLink = raw.trim().replace("&amp;", "&")
                val normalized = makeAbsoluteUrl(cleanLink)?.trimEnd('/') ?: return
                if (normalized.startsWith("http") && !normalized.contains("cdn-cgi") && allSeenLinks.add(normalized)) {
                    rawCandidates.add(Pair(normalized, name))
                }
            }

            // 1. جلب صفحة المشاهدة + استخراج توكنات السيرفرات
            val watchResp = app.get(watchUrl, headers = watchHeaders, interceptor = cfInterceptor)
            val cookies = watchResp.cookies.toMutableMap()
            val refererUrl = encodeUri(watchResp.url.ifBlank { watchUrl })
            val html = watchResp.text
            val doc = watchResp.document

            val csrfToken = Regex("""csrfToken\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.trim()
                ?: doc.selectFirst("meta[name=csrf-token]")?.attr("content")?.trim().orEmpty()
            val watchKey = Regex("""watchResolveKey\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.trim().orEmpty()
            val resolvePath = Regex("""resolveUrl\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.replace("\\/", "/")?.trim()
                ?: "/watch/resolve"
            val resolveEndpoint = makeAbsoluteUrl(resolvePath) ?: "${mainUrl.trimEnd('/')}/watch/resolve"

            val trapTokens = doc.select("[data-honeytoken][data-token]")
                .mapNotNull { it.attr("data-token").trim().takeIf(String::isNotEmpty) }
                .toHashSet()

            val servers = doc.select("#servers .items_container button.btn-server[data-token]")
                .ifEmpty { doc.select("#servers button.btn-server[data-token]") }
                .filter { btn ->
                    val tok = btn.attr("data-token").trim()
                    val style = btn.attr("style").lowercase().replace(" ", "")
                    tok.isNotEmpty() &&
                        !trapTokens.contains(tok) &&
                        !btn.hasAttr("data-honeytoken") &&
                        !style.contains("display:none")
                }
                .map { it.text().trim().ifBlank { "Server" } to it.attr("data-token").trim() }
                .distinctBy { it.second }

            // 2. جلب /m/... واستخراج رابط الـ iframe منه
            if (csrfToken.isNotEmpty() && watchKey.isNotEmpty() && servers.isNotEmpty()) {
                val uri = runCatching { URI(refererUrl) }.getOrNull()
                val origin = if (uri != null) "${uri.scheme}://${uri.authority}" else mainUrl.trimEnd('/')
                val postHeaders = mapOf(
                    "User-Agent" to ua,
                    "Accept" to "application/json",
                    "Content-Type" to "application/json",
                    "X-CSRF-TOKEN" to csrfToken,
                    "X-Requested-With" to "XMLHttpRequest",
                    "X-FP-Event-ID" to "",
                    "Origin" to origin,
                    "Referer" to refererUrl,
                    "Sec-Fetch-Site" to "same-origin",
                    "Sec-Fetch-Mode" to "cors",
                    "Sec-Fetch-Dest" to "empty"
                )

                val semResolve = Semaphore(3)
                servers.mapIndexed { idx, (sName, sTok) ->
                    async(Dispatchers.IO) {
                        semResolve.withPermit {
                            val elapsed = 2200 + (idx * 500)
                            val body = JSONObject().apply {
                                put("key", watchKey)
                                put("token", sTok)
                                put("human_signal", JSONObject().apply {
                                    put("version", 1)
                                    put("elapsed_ms", elapsed)
                                    put("visible_ms", elapsed)
                                    put("pointer", 3 + idx)
                                    put("click", 1 + idx)
                                    put("touch", 0)
                                    put("scroll", 1)
                                    put("key", 0)
                                })
                            }.toString()

                            val postRes = runCatching {
                                app.post(
                                    resolveEndpoint,
                                    headers = postHeaders,
                                    cookies = cookies,
                                    requestBody = body.toRequestBody("application/json; charset=utf-8".toMediaType()),
                                    interceptor = cfInterceptor
                                )
                            }.getOrNull() ?: return@withPermit

                            val json = runCatching { JSONObject(postRes.text) }.getOrNull() ?: return@withPermit
                            if (!json.optBoolean("ok", false)) return@withPermit

                            val mUrl = makeAbsoluteUrl(json.optString("url")) ?: return@withPermit

                            // فتح /m/... لجلب <iframe src> أو Location
                            val mRes = runCatching {
                                app.get(
                                    mUrl,
                                    headers = watchHeaders + ("Referer" to refererUrl),
                                    cookies = cookies,
                                    allowRedirects = false,
                                    interceptor = cfInterceptor
                                )
                            }.getOrNull() ?: return@withPermit

                            if (mRes.code in 301..308) {
                                addCandidate(mRes.headers["Location"], sName)
                            } else {
                                val iframeSrc = mRes.document.select("iframe[src]")
                                    .map { it.absUrl("src").ifBlank { it.attr("src") } }
                                    .firstOrNull { it.isNotBlank() && !it.contains("cdn-cgi") }
                                addCandidate(iframeSrc ?: mUrl, sName)
                            }
                        }
                    }
                }.awaitAll()
            }

            // 3. نفس منطق الإضافة الأخرى لاستدعاء UniversalExtractor بالتوازي
            val candidates = rawCandidates.toList()
            val semaphore = Semaphore(8)

            suspend fun prepareAndSendParallel(linkRaw: String, serverName: String?): Boolean {
                var targetUrl = linkRaw
                var linkEmitted = false

                val interceptedCallback: (ExtractorLink) -> Unit = { l ->
                    linkEmitted = true
                    callback(l)
                }

                try {
                    UniversalExtractor.extract(
                        url = targetUrl,
                        referer = refererUrl,
                        subtitleCallback = subtitleCallback,
                        callback = interceptedCallback,
                        serverName = serverName
                    )
                } catch (e: Exception) {}

                if (!linkEmitted) {
                    val finalUrl = try {
                        app.get(
                            targetUrl,
                            headers = mapOf("Referer" to refererUrl, "User-Agent" to ua),
                            timeout = 8,
                            allowRedirects = true
                        ).url
                    } catch (e: Exception) { targetUrl }

                    if (finalUrl != targetUrl) {
                        try {
                            UniversalExtractor.extract(
                                url = finalUrl,
                                referer = refererUrl,
                                subtitleCallback = subtitleCallback,
                                callback = interceptedCallback,
                                serverName = serverName
                            )
                        } catch (e: Exception) {}
                        targetUrl = finalUrl
                    }
                }

                if (!linkEmitted) {
                    try {
                        loadExtractor(targetUrl, refererUrl, subtitleCallback, interceptedCallback)
                    } catch (e: Exception) {}
                }

                if (!linkEmitted) {
                    try {
                        extractDirect(targetUrl, refererUrl, interceptedCallback)
                    } catch (e: Exception) {}
                }

                return linkEmitted
            }

            val results = candidates.map { pair ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        prepareAndSendParallel(pair.first, pair.second)
                    }
                }
            }.awaitAll()

            results.any { it }
        } catch (e: Exception) {
            Log.e(logTag, "loadLinks error: ${e.message}")
            false
        }
    }

    private suspend fun extractDirect(
        pageUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        preloaded: String? = null
    ): Boolean {
        val requestHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Referer" to referer,
            "Origin" to originOf(referer)
        )

        val html = preloaded
            ?: runCatching { app.get(pageUrl, headers = requestHeaders).text }.getOrNull()
            ?: return false

        val nestedIframes = Regex("""<iframe[^>]+src=["']([^"']+)["']""").findAll(html)
            .map { it.groupValues[1] }
            .filter { it.startsWith("http") && !it.contains("google") && !it.contains("cdn-cgi") }
            .toList()

        for (innerUrl in nestedIframes) {
            if (loadExtractor(innerUrl, referer, {}, callback)) return true
        }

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
                    this.referer = referer
                    this.quality = getQualityFromName(link)
                    this.headers = mapOf(
                        "Referer" to referer,
                        "Origin" to originOf(referer),
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                    )
                }
            )
        }
        return links.isNotEmpty()
    }

    private fun getDomain(url: String): String =
        Regex("""https?://(?:www\.)?([^/]+)""").find(url)?.groupValues?.get(1) ?: name

    private fun originOf(url: String): String =
        Regex("^(https?://[^/]+)").find(url)?.value ?: url
    private fun isCanaryServer(name: String?, rank: Int?, url: String?): Boolean {
        if (rank != null && rank >= 900000) return true
        val n = (name ?: "").lowercase()
        if (n.contains("backup") || n.contains("mirror") || n.contains("cdn player")) return true
        val u = (url ?: "").lowercase()
        return u.contains("/media/watch/") || u.contains("/media/api/") || u.contains("/media/page/")
    }

    private fun parseEmbedUrls(html: String): List<String> {
        val out = linkedSetOf<String>()
        val cleaned = html
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&amp;", "&")

        val jsonParseRegex = Regex("""JSON\.parse\(\s*['"]([\s\S]*?)['"]\s*\)""")
        for (match in jsonParseRegex.findAll(cleaned)) {
            val raw = match.groupValues[1].replace("\\/", "/")
            try {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val url = obj.optString("url").ifBlank { obj.optString("src") }
                    val name = obj.optString("name")
                    val rank = obj.optInt("rank", 0)
                    if (url.isNotBlank() && !isCanaryServer(name, rank, url)) {
                        out.add(url)
                    }
                }
            } catch (e1: JSONException) {
                try {
                    val obj = JSONObject(raw)
                    val url = obj.optString("url").ifBlank { obj.optString("src") }
                    val name = obj.optString("name")
                    val rank = obj.optInt("rank", 0)
                    if (url.isNotBlank() && !isCanaryServer(name, rank, url)) out.add(url)
                } catch (e2: JSONException) {
                    Log.w(logTag, "parseEmbedUrls -> could not parse JSON block: ${e2.message}")
                }
            }
        }

        if (out.isEmpty()) {
            Regex("""["']url["']\s*:\s*["']((?:\\.|[^"'])+)["']""")
                .findAll(cleaned)
                .forEach { m ->
                    val u = m.groupValues[1].replace("\\/", "/")
                    if (u.startsWith("http")) out.add(u)
                }
        }

        return out.toList()
    }

    private suspend fun resolveEmbedUrl(
        embedUrl: String,
        watchUrl: String,
        userAgent: String,
        sessionCookies: Map<String, String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        depth: Int = 0
    ): Boolean {
        if (depth > 4) return false
        val target = makeAbsoluteUrl(embedUrl) ?: return false
        val targetHost = runCatching { URI(target).host }.getOrNull()
        val mainHost = runCatching { URI(mainUrl).host }.getOrNull()

        if (targetHost != null && mainHost != null && targetHost.equals(mainHost, ignoreCase = true)) {
            return runCatching {
                val navHeaders = mapOf(
                    "User-Agent" to userAgent,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "ar-IQ,ar;q=0.9,en-US;q=0.8,en;q=0.7",
                    "Upgrade-Insecure-Requests" to "1",
                    "Referer" to watchUrl,
                    "Sec-Fetch-Site" to "same-origin",
                    "Sec-Fetch-Mode" to "navigate",
                    "Sec-Fetch-Dest" to "iframe",
                    "sec-ch-ua" to "\"Chromium\";v=\"158\", \"Not.A/Brand\";v=\"24\", \"Google Chrome\";v=\"158\"",
                    "sec-ch-ua-mobile" to "?1",
                    "sec-ch-ua-platform" to "\"Android\""
                )

                val resp = app.get(
                    target,
                    headers = navHeaders,
                    cookies = sessionCookies,
                    allowRedirects = false,
                    interceptor = cfInterceptor
                )

                if (resp.code in 301..308) {
                    val location = resp.headers["Location"]?.trim()
                    if (!location.isNullOrBlank()) {
                        val nextUrl = runCatching { URI(target).resolve(location).toString() }
                            .getOrElse { makeAbsoluteUrl(location) ?: location }
                        return@runCatching resolveEmbedUrl(
                            nextUrl, watchUrl, userAgent, sessionCookies, subtitleCallback, callback, depth + 1
                        )
                    }
                }

                if (resp.code in 200..299) {
                    val html = resp.text
                    val doc = resp.document

                    for (iframe in doc.select("iframe[src]")) {
                        val src = iframe.absUrl("src").ifBlank { makeAbsoluteUrl(iframe.attr("src")) }
                        if (!src.isNullOrBlank() && !src.contains("cdn-cgi")) {
                            return@runCatching resolveEmbedUrl(
                                src, watchUrl, userAgent, sessionCookies, subtitleCallback, callback, depth + 1
                            )
                        }
                    }

                    val jsRedirect = Regex("""(?:window\.)?location(?:\.href)?\s*=\s*["'](https?://[^"']+)["']""")
                        .find(html)?.groupValues?.get(1)
                    if (!jsRedirect.isNullOrBlank()) {
                        return@runCatching resolveEmbedUrl(
                            jsRedirect, watchUrl, userAgent, sessionCookies, subtitleCallback, callback, depth + 1
                        )
                    }

                    val innerLinks = parseEmbedUrls(html)
                    for (inner in innerLinks) {
                        if (resolveEmbedUrl(inner, watchUrl, userAgent, sessionCookies, subtitleCallback, callback, depth + 1)) {
                            return@runCatching true
                        }
                    }
                }
                false
            }.getOrDefault(false)
        }

        val lower = target.lowercase()
        val isM3u8 = lower.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains("/hls/")
        val isVideo = lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm")
        if (isM3u8 || isVideo) {
            callback(
                newExtractorLink(
                    source = this.name,
                    name = "مباشر",
                    url = target,
                ) {
                    this.referer = watchUrl
                    this.quality = -1
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                }
            )
            return true
        }

        return loadExtractor(target, watchUrl, subtitleCallback, callback)
    }
}
}
