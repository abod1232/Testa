package com.replaymatch

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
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
        // 1. استخراج شعار أحد الفريقين من خلفية CSS داخل div.backMatch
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

        // 2. احتياطياً: صورة <img> داخل بطاقة الفريق أو شعار الموقع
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

        val visitedUrls = ConcurrentHashMap.newKeySet<String>()
        val emittedStreams = ConcurrentHashMap.newKeySet<String>()
        var foundAny = false

        for (playerUrl in candidatePlayers) {
            try {
                val playerDoc = app.get(playerUrl).document
                val serverLinks = playerDoc.select("ul.aplr-menu li a.aplr-link")

                if (serverLinks.isNotEmpty()) {
                    val results = serverLinks.mapIndexed { idx, link ->
                        async {
                            val sUrl = fixUrl(link.attr("href"))
                            val sName = link.text().trim().ifEmpty { "سيرفر ${idx + 1}" }
                            extractFromUrl(
                                url = sUrl,
                                referer = playerUrl,
                                serverName = sName,
                                depth = 0,
                                visitedUrls = visitedUrls,
                                emittedStreams = emittedStreams,
                                subtitleCallback = subtitleCallback,
                                callback = callback
                            )
                        }
                    }.awaitAll()
                    if (results.any { it }) foundAny = true
                } else {
                    if (extractFromUrl(
                            url = playerUrl,
                            referer = data,
                            serverName = "البث المباشر",
                            depth = 0,
                            visitedUrls = visitedUrls,
                            emittedStreams = emittedStreams,
                            subtitleCallback = subtitleCallback,
                            callback = callback
                        )
                    ) {
                        foundAny = true
                    }
                }
            } catch (e: Exception) {
                logError(e)
            }
        }

        foundAny
    }

    private suspend fun extractFromUrl(
        url: String,
        referer: String,
        serverName: String,
        depth: Int,
        visitedUrls: MutableSet<String>,
        emittedStreams: MutableSet<String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (url.isBlank() || depth > 3 || !visitedUrls.add(url)) return false

        return try {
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
            var found = false

            val streamRegex = Regex(
                """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4)(?:\?[^\s"'<>\\]*)?""",
                RegexOption.IGNORE_CASE
            )
            streamRegex.findAll(searchContent).forEach { match ->
                val streamUrl = match.value.replace("\\/", "/").trim()
                if (emittedStreams.add(streamUrl)) {
                    val linkType = when {
                        streamUrl.contains(".mpd", ignoreCase = true) -> ExtractorLinkType.DASH
                        streamUrl.contains(".mp4", ignoreCase = true) -> ExtractorLinkType.VIDEO
                        else -> ExtractorLinkType.M3U8
                    }
                    callback.invoke(
                        newExtractorLink(
                            source = this.name,
                            name = serverName,
                            url = streamUrl,
                            type = linkType
                        ) {
                            this.referer = url
                            this.quality = Qualities.P720.value
                        }
                    )
                    found = true
                }
            }

            if (found) return true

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

            for (iframeUrl in nestedIframes) {
                if (extractFromUrl(
                        url = iframeUrl,
                        referer = url,
                        serverName = serverName,
                        depth = depth + 1,
                        visitedUrls = visitedUrls,
                        emittedStreams = emittedStreams,
                        subtitleCallback = subtitleCallback,
                        callback = callback
                    )
                ) {
                    found = true
                }
            }

            if (!found) {
                found = loadExtractor(url, referer, subtitleCallback, callback)
            }

            found
        } catch (e: Exception) {
            logError(e)
            false
        }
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
