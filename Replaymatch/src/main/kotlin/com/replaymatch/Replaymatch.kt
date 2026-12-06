package com.replaymatch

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
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class GetKooraProvider : MainAPI() {

    override var name = "GetKoora"
    override var mainUrl = "https://getkoora.quest"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live)

    override val mainPage = mainPageOf(
        "$mainUrl/matches-today/" to "مباريات اليوم",
        "$mainUrl/matches-yesterday/" to "مباريات الأمس",
        "$mainUrl/matches-tomorrow/" to "مباريات الغد",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        val document = app.get(request.data).document
        val items = parseMatches(document)
        return newHomePageResponse(request.name, items, hasNext = false)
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

        val posterUrl = fixUrl(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: extractImageUrl(document.selectFirst(".TM1 .TM_Logo img"))
        )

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

        val visitedUrls = mutableSetOf<String>()
        val emittedStreams = mutableSetOf<String>()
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
            var found = false

            // 1. البحث عن روابط m3u8 أو mpd مباشرة (مثل syria-player و blogspot)
            val streamRegex = Regex(
                """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd)(?:\?[^\s"'<>\\]*)?""",
                RegexOption.IGNORE_CASE
            )
            streamRegex.findAll(decodedHtml).forEach { match ->
                val streamUrl = match.value.replace("\\/", "/")
                if (emittedStreams.add(streamUrl)) {
                    val linkType = if (streamUrl.contains(".mpd", ignoreCase = true)) {
                        ExtractorLinkType.DASH
                    } else {
                        ExtractorLinkType.M3U8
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

            // 2. متابعة أي iframe داخلي (مثل AlbaPlayer -> syria-player / matchlivehd)
            val doc = org.jsoup.Jsoup.parse(decodedHtml, url)
            val nestedIframes = doc.select("iframe").mapNotNull { iframe ->
                val src = iframe.attr("data-src").ifBlank { iframe.attr("src") }
                val fixed = fixUrl(src)
                if (fixed.isNotBlank() &&
                    fixed != "about:blank" &&
                    !fixed.contains("google") &&
                    !fixed.contains("facebook")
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

            // 3. محاولة أخيرة عبر مستخرجات CloudStream الافتراضية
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
