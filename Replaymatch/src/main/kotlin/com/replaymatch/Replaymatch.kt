package com.replaymatch

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

class GetKooraProvider : MainAPI() {

    override var name = "GetKoora"
    override var mainUrl = "https://getkoora.quest"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live)

    private data class CachedStream(
        val url: String,
        val referer: String,
        val type: ExtractorLinkType
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = coroutineScope {
        if (page > 1) {
            return@coroutineScope newHomePageResponse(emptyList(), hasNext = false)
        }

        val todayDeferred = async { runCatching { app.get("$mainUrl/matches-today/").document }.getOrNull() }
        val tomorrowDeferred = async { runCatching { app.get("$mainUrl/matches-tomorrow/").document }.getOrNull() }
        val yesterdayDeferred = async { runCatching { app.get("$mainUrl/matches-yesterday/").document }.getOrNull() }

        val todayDoc = todayDeferred.await()
        val tomorrowDoc = tomorrowDeferred.await()
        val yesterdayDoc = yesterdayDeferred.await()

        val lists = mutableListOf<HomePageList>()

        if (todayDoc != null) {
            val todayElements = todayDoc.select("div.AY_Match")

            val liveItems = todayElements.filter { isLiveMatch(it) }.mapNotNull { parseMatchElement(it) }
            val finishedItems = todayElements.filter { isFinishedMatch(it) }.mapNotNull { parseMatchElement(it) }
            val upcomingItems = todayElements.filter { !isLiveMatch(it) && !isFinishedMatch(it) }.mapNotNull { parseMatchElement(it) }
            val allTodayItems = todayElements.mapNotNull { parseMatchElement(it) }

            // 1. مباشر 🔴
            if (liveItems.isNotEmpty()) {
                lists.add(HomePageList("مباشر 🔴", liveItems))
            }

            // 2. انتهت 🔵
            if (finishedItems.isNotEmpty()) {
                lists.add(HomePageList("انتهت 🔵", finishedItems))
            }

            // 3. البقية
            if (upcomingItems.isNotEmpty()) {
                lists.add(HomePageList("قادمة ⏳", upcomingItems))
            }

            if (allTodayItems.isNotEmpty()) {
                lists.add(HomePageList("مباريات اليوم", allTodayItems))
            }
        }

        if (tomorrowDoc != null) {
            val tomorrowItems = parseMatches(tomorrowDoc)
            if (tomorrowItems.isNotEmpty()) {
                lists.add(HomePageList("مباريات الغد", tomorrowItems))
            }
        }

        if (yesterdayDoc != null) {
            val yesterdayItems = parseMatches(yesterdayDoc)
            if (yesterdayItems.isNotEmpty()) {
                lists.add(HomePageList("مباريات الأمس", yesterdayItems))
            }
        }

        newHomePageResponse(lists, hasNext = false)
    }

    private fun isFinishedMatch(el: Element): Boolean {
        val classes = el.classNames().map { it.lowercase() }
        val stat = el.selectFirst(".MT_Stat")?.text()?.trim().orEmpty()
        return classes.any { it in setOf("finished", "ended", "done") } ||
            stat.contains("انتهت") ||
            stat.contains("إنتهت")
    }

    private fun isLiveMatch(el: Element): Boolean {
        if (isFinishedMatch(el)) return false
        val classes = el.classNames().map { it.lowercase() }
        val stat = el.selectFirst(".MT_Stat")?.text()?.trim().orEmpty()
        val liveKeywords = listOf("جارية", "مباشر", "الآن", "الشوط", "شوط", "استراحة", "بين الشوطين", "إضافي", "ترجيح")
        return classes.any { it in setOf("live", "now", "started", "playing", "inplay") } ||
            liveKeywords.any { stat.contains(it) }
    }

    private fun parseMatches(document: Document): List<SearchResponse> {
        return document.select("div.AY_Match").mapNotNull { match ->
            parseMatchElement(match)
        }
    }

    private fun parseMatchElement(el: Element): SearchResponse? {
        val linkEl = el.selectFirst("> a[href]") ?: el.selectFirst("a[href]") ?: return null
        val url = fixUrl(linkEl.attr("href"))
        if (url.isBlank()) return null

        val team1 = el.selectFirst(".TM1 .TM_Name")?.text()?.trim().orEmpty()
        val team2 = el.selectFirst(".TM2 .TM_Name")?.text()?.trim().orEmpty()
        val time = el.selectFirst(".MT_Time")?.text()?.trim().orEmpty()
        val status = el.selectFirst(".MT_Stat")?.text()?.trim().orEmpty()

        val title = buildString {
            if (team1.isNotEmpty() && team2.isNotEmpty()) {
                append("$team1 ضد $team2")
            } else {
                append(linkEl.attr("title").ifBlank { "مباراة" })
            }
            val meta = listOf(time, status).filter { it.isNotEmpty() }
            if (meta.isNotEmpty()) {
                append(" (${meta.joinToString(" - ")})")
            }
        }

        val imgEl = el.selectFirst(".TM1 .TM_Logo img") ?: el.selectFirst(".TM2 .TM_Logo img")
        val posterUrl = extractImageUrl(imgEl)

        return newMovieSearchResponse(
            name = title,
            url = url,
            type = TvType.Live
        ) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun search(query: String): List<SearchResponse> = coroutineScope {
        val q = query.trim()
        if (q.isEmpty()) return@coroutineScope emptyList()

        val pages = listOf(
            "$mainUrl/matches-today/",
            "$mainUrl/matches-yesterday/",
            "$mainUrl/matches-tomorrow/"
        )

        val allMatches = pages.map { pageUrl ->
            async {
                runCatching {
                    val doc = app.get(pageUrl).document
                    doc.select("div.AY_Match").filter { el ->
                        el.text().contains(q, ignoreCase = true)
                    }.mapNotNull { parseMatchElement(it) }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()

        allMatches.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document

        val title = document.selectFirst("h1.EntryTitle")?.text()?.trim()
            ?: document.selectFirst("title")?.text()?.trim()
            ?: return null

        val posterUrl = extractMatchPageTeamPoster(document)

        val infoRows = document.select("table tr").mapNotNull { row ->
            val cells = row.select("th, td").map { it.text().trim() }.filter { it.isNotEmpty() }
            if (cells.size >= 2) "${cells[0]}: ${cells.drop(1).joinToString(" - ")}" else null
        }
        val plot = infoRows.joinToString("\n").ifBlank {
            document.selectFirst(".match-stream-box h3")?.text()?.trim().orEmpty()
        }

        return newMovieLoadResponse(
            name = title,
            url = url,
            type = TvType.Live,
            dataUrl = url
        ) {
            this.posterUrl = posterUrl
            this.plot = plot
        }
    }

    private fun extractMatchPageTeamPoster(document: Document): String {
        document.select("div.backMatch div.McTeam div.TmFlag, div.McTeam .TmFlag").forEach { flagEl ->
            val style = flagEl.attr("style")
            val bgMatch = Regex("""url\(['"]?(.*?)['"]?\)""").find(style)
            val bgUrl = bgMatch?.groupValues?.get(1)?.trim().orEmpty()
            if (bgUrl.isNotBlank() && !bgUrl.startsWith("data:image")) {
                return fixUrl(bgUrl)
            }
            val dataBg = flagEl.attr("data-bg").ifBlank { flagEl.attr("data-src") }.trim()
            if (dataBg.isNotBlank() && !dataBg.startsWith("data:image")) {
                return fixUrl(dataBg)
            }
        }

        val imgFallback = extractImageUrl(
            document.selectFirst(".McTeam img, .TM1 .TM_Logo img, .TM2 .TM_Logo img")
        )
        if (imgFallback.isNotBlank()) return imgFallback

        return fixUrl(document.selectFirst("meta[property=og:image]")?.attr("content") ?: "")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = coroutineScope {
        val document = app.get(data).document
        val candidatePlayers = linkedSetOf<String>()

        document.select("#stream-iframe, .match-stream-box iframe").forEach { iframe ->
            val src = iframe.attr("data-litespeed-src")
                .ifBlank { iframe.attr("data-src") }
                .ifBlank { iframe.attr("src") }
            if (src.isNotBlank() && src != "about:blank") {
                candidatePlayers.add(fixUrl(src))
            }
        }

        document.selectFirst("#stream-open-link")?.attr("href")?.let { href ->
            if (href.isNotBlank()) {
                candidatePlayers.add(fixUrl(href))
            }
        }

        if (candidatePlayers.isEmpty()) return@coroutineScope false

        // كاش مؤقت لكل جلسة loadLinks: يمنع إعادة طلب نفس رابط المشغل، لكنه يعيد روابطه للسيرفرات المكررة
        val streamCache = ConcurrentHashMap<String, CompletableDeferred<List<CachedStream>>>()
        var foundAny = false

        for (playerUrl in candidatePlayers) {
            try {
                val playerDoc = app.get(playerUrl).document
                val serverLinks = playerDoc.select("ul.aplr-menu li a.aplr-link")

                if (serverLinks.isNotEmpty()) {
                    val serverResults = serverLinks.mapIndexed { idx, link ->
                        async {
                            val sUrl = fixUrl(link.attr("href"))
                            val sName = link.text().trim().ifEmpty { "سيرفر ${idx + 1}" }
                            val streams = resolveStreamsWithCache(
                                url = sUrl,
                                referer = playerUrl,
                                depth = 0,
                                pathVisited = emptySet(),
                                streamCache = streamCache
                            )
                            sName to Pair(sUrl, streams)
                        }
                    }.awaitAll()

                    for ((sName, pair) in serverResults) {
                        val (sUrl, streams) = pair
                        if (streams.isNotEmpty()) {
                            streams.forEach { stream ->
                                callback.invoke(
                                    newExtractorLink(
                                        source = this@GetKooraProvider.name,
                                        name = sName,
                                        url = stream.url,
                                        type = stream.type
                                    ) {
                                        this.referer = stream.referer
                                        this.quality = Qualities.P720.value
                                    }
                                )
                            }
                            foundAny = true
                        } else {
                            if (loadExtractor(sUrl, playerUrl, subtitleCallback, callback)) {
                                foundAny = true
                            }
                        }
                    }
                } else {
                    val streams = resolveStreamsWithCache(
                        url = playerUrl,
                        referer = data,
                        depth = 0,
                        pathVisited = emptySet(),
                        streamCache = streamCache
                    )
                    if (streams.isNotEmpty()) {
                        streams.forEach { stream ->
                            callback.invoke(
                                newExtractorLink(
                                    source = this@GetKooraProvider.name,
                                    name = "البث المباشر",
                                    url = stream.url,
                                    type = stream.type
                                ) {
                                    this.referer = stream.referer
                                    this.quality = Qualities.P720.value
                                }
                            )
                        }
                        foundAny = true
                    } else if (loadExtractor(playerUrl, data, subtitleCallback, callback)) {
                        foundAny = true
                    }
                }
            } catch (e: Exception) {
                logError(e)
            }
        }

        foundAny
    }

    private suspend fun resolveStreamsWithCache(
        url: String,
        referer: String,
        depth: Int,
        pathVisited: Set<String>,
        streamCache: ConcurrentHashMap<String, CompletableDeferred<List<CachedStream>>>
    ): List<CachedStream> {
        if (url.isBlank() || depth > 3 || url in pathVisited) return emptyList()

        // إذا تم طلب هذا المشغل أو يجري طلبه حالياً، ننتظر نتيجته دون إرسال طلب جديد
        streamCache[url]?.let { return it.await() }

        val newDeferred = CompletableDeferred<List<CachedStream>>()
        val existing = streamCache.putIfAbsent(url, newDeferred)
        if (existing != null) {
            return existing.await()
        }

        val nextPath = pathVisited + url
        var resolved: List<CachedStream> = emptyList()

        try {
            val response = app.get(url, referer = referer)
            val decodedHtml = decodeHexEscapes(response.text)

            val b64Regex = Regex(
                """(?:AlbaPlayerControl|atob)\(\s*["']([A-Za-z0-9+/=]+)["']""",
                RegexOption.IGNORE_CASE
            )
            val decodedExtra = b64Regex.findAll(decodedHtml).mapNotNull { m ->
                runCatching {
                    Base64.decode(m.groupValues[1], Base64.DEFAULT)
                        .toString(Charsets.UTF_8)
                        .trim()
                }.getOrNull()
            }.joinToString("\n")

            val searchContent = "$decodedHtml\n$decodedExtra"

            val streamRegex = Regex(
                """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4)(?:\?[^\s"'<>\\]*)?""",
                RegexOption.IGNORE_CASE
            )

            val directStreams = streamRegex.findAll(searchContent).map { match ->
                val streamUrl = match.value.replace("\\/", "/").trim()
                val linkType = when {
                    streamUrl.contains(".mpd", ignoreCase = true) -> ExtractorLinkType.DASH
                    streamUrl.contains(".mp4", ignoreCase = true) -> ExtractorLinkType.VIDEO
                    else -> ExtractorLinkType.M3U8
                }
                CachedStream(url = streamUrl, referer = url, type = linkType)
            }.distinctBy { it.url }.toList()

            if (directStreams.isNotEmpty()) {
                resolved = directStreams
            } else {
                val doc = Jsoup.parse(decodedHtml, url)
                val nestedIframes = doc.select("iframe").mapNotNull { iframe ->
                    val src = iframe.attr("data-litespeed-src")
                        .ifBlank { iframe.attr("data-src") }
                        .ifBlank { iframe.attr("src") }
                    val fixed = fixUrl(src)
                    if (fixed.isNotBlank() &&
                        fixed != "about:blank" &&
                        !fixed.contains("google") &&
                        !fixed.contains("facebook") &&
                        !fixed.contains("doubleclick")
                    ) fixed else null
                }

                val nestedResults = mutableListOf<CachedStream>()
                for (iframeUrl in nestedIframes) {
                    nestedResults.addAll(
                        resolveStreamsWithCache(
                            url = iframeUrl,
                            referer = url,
                            depth = depth + 1,
                            pathVisited = nextPath,
                            streamCache = streamCache
                        )
                    )
                }
                resolved = nestedResults.distinctBy { it.url }
            }
        } catch (e: Exception) {
            logError(e)
            resolved = emptyList()
        } finally {
            newDeferred.complete(resolved)
        }

        return resolved
    }

    private fun decodeHexEscapes(input: String): String {
        if (!input.contains("\\x")) return input
        return Regex("""\\x([0-9a-fA-F]{2})""").replace(input) { match ->
            match.groupValues[1].toInt(16).toChar().toString()
        }
    }

    private fun extractImageUrl(img: Element?): String {
        if (img == null) return ""
        val candidates = listOf(
            img.attr("data-src"),
            img.attr("data-lazy-src"),
            img.attr("src")
        )
        val valid = candidates.firstOrNull { it.isNotBlank() && !it.startsWith("data:image") } ?: ""
        return fixUrl(valid)
    }

    private fun fixUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> mainUrl.trimEnd('/') + trimmed
            else -> mainUrl.trimEnd('/') + "/" + trimmed
        }
    }
}
