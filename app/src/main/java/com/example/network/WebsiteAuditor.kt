package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class AuditSeverity(val label: String, val weight: Int) {
    CRITICAL("Critical", 18),
    WARNING("Warning", 8),
    INFO("Info", 3),
    PASS("Pass", 0)
}

data class AuditFinding(
    val category: String,
    val title: String,
    val detail: String,
    val fixHint: String,
    val severity: AuditSeverity
)

data class WebsiteAuditReport(
    val inputUrl: String,
    val finalUrl: String,
    val statusCode: Int,
    val statusMessage: String,
    val responseTimeMs: Long,
    val contentLengthBytes: Int,
    val contentType: String,
    val redirectCount: Int,
    val isHttps: Boolean,
    val pageTitle: String,
    val score: Int,
    val findings: List<AuditFinding>,
    val htmlExcerpt: String
) {
    fun toPlainSummary(): String = buildString {
        appendLine("Website Audit Report: $finalUrl")
        appendLine("Score: $score/100 | HTTP: $statusCode $statusMessage | Time: ${responseTimeMs}ms | Size: ${contentLengthBytes / 1024}KB | HTTPS: ${if (isHttps) "Yes" else "No"}")
        if (pageTitle.isNotBlank()) appendLine("Title: $pageTitle")
        appendLine()
        val issues = findings.filter { it.severity != AuditSeverity.PASS }
        if (issues.isEmpty()) {
            appendLine("Koi major issue nahi mila.")
        } else {
            issues.forEach { f ->
                appendLine("[${f.severity.label.uppercase(Locale.ROOT)} - ${f.category}] ${f.title}")
                appendLine("  ${f.detail}")
                appendLine("  Fix: ${f.fixHint}")
            }
        }
    }.trim()
}

object WebsiteAuditor {

    private const val MAX_REDIRECTS = 4
    private const val MAX_BODY_BYTES = 256 * 1024 // 256 KB
    private const val MAX_HTML_EXCERPT_CHARS = 6_000

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val URL_REGEX = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val AUDIT_INTENT_KEYWORDS = listOf(
        "bug", "bugs", "audit", "scan", "check", "error", "issue", "issues",
        "broken", "inspect", "debug", "analyze", "analyse", "seo", "speed", "security",
        "dhund", "dhundh", "dhundo", "dekho", "kya dikkat", "problem"
    )

    fun extractAuditUrlFromPrompt(prompt: String): String? {
        val match = URL_REGEX.find(prompt)?.value?.trimEnd('.', ',', ';', '!', '?') ?: return null
        val normalized = normalizeUrl(match) ?: return null
        val lower = prompt.lowercase(Locale.ROOT)
        val isBareUrl = prompt.trim().equals(match, ignoreCase = true)
        val hasAuditIntent = AUDIT_INTENT_KEYWORDS.any { it in lower }
        return if (isBareUrl || hasAuditIntent) normalized else null
    }

    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val withScheme = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            "://" in trimmed -> return null // Reject non-HTTP(S) schemes like file://, javascript:, ftp://
            trimmed.startsWith("javascript:", ignoreCase = true) ||
                trimmed.startsWith("data:", ignoreCase = true) ||
                trimmed.startsWith("content:", ignoreCase = true) -> return null
            else -> "https://$trimmed"
        }
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.host.isBlank() || !parsed.host.contains('.')) {
            // Allow blocking localhost clearly later rather than treating as malformed, unless invalid
            return null
        }
        return parsed.toString()
    }

    internal fun isBlockedIpAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        return when (address) {
            is Inet4Address -> {
                val b = address.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                // Block 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 192.0.0.0/24, 198.18.0.0/15, 224.0.0.0/4+
                first == 0 ||
                    (first == 100 && second in 64..127) ||
                    (first == 192 && second == 0 && (b[2].toInt() and 0xFF) == 0) ||
                    (first == 198 && second in 18..19) ||
                    first >= 224
            }
            is Inet6Address -> {
                val b = address.address
                val first = b[0].toInt() and 0xFF
                // Block fc00::/7 (unique local IPv6)
                (first and 0xFE) == 0xFC
            }
            else -> true
        }
    }

    private fun validateHostPublic(url: HttpUrl) {
        val host = url.host.lowercase(Locale.ROOT)
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
            throw SecurityException("Local ya internal address scan nahi kiya ja sakta.")
        }
        val addresses = InetAddress.getAllByName(host)
        if (addresses.isEmpty()) {
            throw IllegalArgumentException("Website domain resolve nahi hua.")
        }
        if (addresses.any { isBlockedIpAddress(it) }) {
            throw SecurityException("Private ya local network address block kiya gaya hai.")
        }
    }

    suspend fun audit(rawUrl: String): Result<WebsiteAuditReport> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeUrl(rawUrl)
                ?: throw IllegalArgumentException("Valid public website URL daalein (jaise https://example.com).")

            var currentUrl = normalized.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid URL format.")

            var redirects = 0
            val startTime = System.currentTimeMillis()
            var response = executeValidatedGet(currentUrl)

            try {
                while (response.code in listOf(301, 302, 303, 307, 308) && redirects < MAX_REDIRECTS) {
                    val location = response.header("Location") ?: break
                    val nextUrl = currentUrl.resolve(location)
                        ?: throw IllegalArgumentException("Invalid redirect URL mila.")
                    if (nextUrl.scheme != "http" && nextUrl.scheme != "https") {
                        throw SecurityException("Unsafe redirect scheme block kiya gaya.")
                    }
                    if (nextUrl.username.isNotEmpty() || nextUrl.password.isNotEmpty()) {
                        throw SecurityException("Redirect URL with credentials block kiya gaya.")
                    }
                    response.close()
                    redirects++
                    currentUrl = nextUrl
                    response = executeValidatedGet(currentUrl)
                }

                val elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                val isTextual = contentType.isEmpty() ||
                    contentType.contains("html") ||
                    contentType.contains("xml") ||
                    contentType.contains("text/") ||
                    contentType.contains("json")

                val bodyBytes = if (isTextual) {
                    readBoundedBytes(response, MAX_BODY_BYTES)
                } else {
                    ByteArray(0)
                }
                val html = if (isTextual) String(bodyBytes, Charsets.UTF_8) else ""
                val headersMap = buildMap<String, String> {
                    for (i in 0 until response.headers.size) {
                        val name = response.headers.name(i).lowercase(Locale.ROOT)
                        put(name, response.headers.value(i))
                    }
                }

                val findings = analyzeResponse(
                    finalUrl = currentUrl.toString(),
                    statusCode = response.code,
                    responseTimeMs = elapsedMs,
                    bodySizeBytes = bodyBytes.size,
                    contentType = contentType,
                    redirectCount = redirects,
                    headers = headersMap,
                    html = html
                )

                val pageTitle = extractPageTitle(html)
                val score = computeScore(findings)

                WebsiteAuditReport(
                    inputUrl = normalized,
                    finalUrl = currentUrl.toString(),
                    statusCode = response.code,
                    statusMessage = response.message.ifBlank { statusFallback(response.code) },
                    responseTimeMs = elapsedMs,
                    contentLengthBytes = bodyBytes.size,
                    contentType = contentType.ifBlank { "unknown" },
                    redirectCount = redirects,
                    isHttps = currentUrl.isHttps,
                    pageTitle = pageTitle,
                    score = score,
                    findings = findings.sortedBy { it.severity.ordinal },
                    htmlExcerpt = html.take(MAX_HTML_EXCERPT_CHARS)
                )
            } finally {
                response.close()
            }
        }
    }

    private fun executeValidatedGet(url: HttpUrl) = run {
        validateHostPublic(url)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "SaathiAI-SiteAudit/1.0 (+Android)")
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
            .build()
        client.newCall(request).execute()
    }

    private fun readBoundedBytes(response: okhttp3.Response, maxBytes: Int): ByteArray {
        val stream = response.body?.byteStream() ?: return ByteArray(0)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val toRead = minOf(buffer.size, maxBytes - total)
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
        }
        return out.toByteArray()
    }

    private fun statusFallback(code: Int): String = when (code) {
        200 -> "OK"
        301 -> "Moved Permanently"
        302 -> "Found"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        500 -> "Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> ""
    }

    internal fun extractPageTitle(html: String): String {
        val regex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        return regex.find(html)?.groupValues?.getOrNull(1)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(120)
            .orEmpty()
    }

    internal fun computeScore(findings: List<AuditFinding>): Int {
        val penalty = findings.sumOf { it.severity.weight }
        return (100 - penalty).coerceIn(0, 100)
    }

    internal fun analyzeResponse(
        finalUrl: String,
        statusCode: Int,
        responseTimeMs: Long,
        bodySizeBytes: Int,
        contentType: String,
        redirectCount: Int,
        headers: Map<String, String>,
        html: String
    ): List<AuditFinding> {
        val findings = mutableListOf<AuditFinding>()
        val isHttps = finalUrl.startsWith("https://", ignoreCase = true)

        // 1. HTTP Status
        when {
            statusCode in 200..299 -> findings += AuditFinding(
                category = "Availability",
                title = "Page sahi load ho raha hai (HTTP $statusCode)",
                detail = "Server ne valid success response bheja.",
                fixHint = "Koi action zaroori nahi.",
                severity = AuditSeverity.PASS
            )
            statusCode in 400..499 -> findings += AuditFinding(
                category = "Availability",
                title = "Client error HTTP $statusCode",
                detail = "Page missing, forbidden, ya blocked ho sakta hai.",
                fixHint = "URL path, routing, ya page permissions check karein.",
                severity = AuditSeverity.CRITICAL
            )
            statusCode >= 500 -> findings += AuditFinding(
                category = "Availability",
                title = "Server error HTTP $statusCode",
                detail = "Website ke server par crash ya overload aa raha hai.",
                fixHint = "Server logs, backend exceptions aur uptime check karein.",
                severity = AuditSeverity.CRITICAL
            )
            else -> findings += AuditFinding(
                category = "Availability",
                title = "Unexpected HTTP $statusCode",
                detail = "Redirect limit exceed hui ya unusual status code mila.",
                fixHint = "Redirect chain simplify karein.",
                severity = AuditSeverity.WARNING
            )
        }

        // 2. HTTPS check
        if (!isHttps) {
            findings += AuditFinding(
                category = "Security",
                title = "HTTPS enabled nahi hai",
                detail = "Page plain HTTP par load hua — user data encrypt nahi hota.",
                fixHint = "SSL/TLS certificate lagayein aur HTTP se HTTPS par 301 redirect set karein.",
                severity = AuditSeverity.CRITICAL
            )
        } else {
            findings += AuditFinding(
                category = "Security",
                title = "HTTPS active hai",
                detail = "Connection encrypted hai.",
                fixHint = "Keep SSL certificate renewed.",
                severity = AuditSeverity.PASS
            )
        }

        // 3. Security headers
        if (isHttps && !headers.containsKey("strict-transport-security")) {
            findings += AuditFinding(
                category = "Security",
                title = "HSTS header missing hai",
                detail = "Strict-Transport-Security header nahi mila.",
                fixHint = "Add header: Strict-Transport-Security: max-age=31536000; includeSubDomains",
                severity = AuditSeverity.WARNING
            )
        }
        if (!headers.containsKey("content-security-policy")) {
            findings += AuditFinding(
                category = "Security",
                title = "Content-Security-Policy (CSP) missing",
                detail = "Browser script/resource restrictions define nahi hain.",
                fixHint = "Trusted sources allow karte hue Content-Security-Policy header add karein.",
                severity = AuditSeverity.WARNING
            )
        }
        if (!headers.containsKey("x-content-type-options")) {
            findings += AuditFinding(
                category = "Security",
                title = "X-Content-Type-Options header missing",
                detail = "MIME-type sniffing protection header absent hai.",
                fixHint = "Add header: X-Content-Type-Options: nosniff",
                severity = AuditSeverity.INFO
            )
        }
        if (!headers.containsKey("x-frame-options") &&
            !(headers["content-security-policy"].orEmpty().contains("frame-ancestors", ignoreCase = true))
        ) {
            findings += AuditFinding(
                category = "Security",
                title = "Clickjacking protection missing",
                detail = "Na X-Frame-Options mila aur na CSP frame-ancestors.",
                fixHint = "Add header: X-Frame-Options: DENY ya CSP frame-ancestors 'self'.",
                severity = AuditSeverity.INFO
            )
        }
        if (!headers.containsKey("referrer-policy")) {
            findings += AuditFinding(
                category = "Security",
                title = "Referrer-Policy header missing",
                detail = "External links par referrer info control nahi ki gayi hai.",
                fixHint = "Add header: Referrer-Policy: strict-origin-when-cross-origin",
                severity = AuditSeverity.INFO
            )
        }

        // 4. Performance
        when {
            responseTimeMs > 2500 -> findings += AuditFinding(
                category = "Performance",
                title = "Slow server response (${responseTimeMs}ms)",
                detail = "Page reply aane mein 2.5 second se zyada lage.",
                fixHint = "CDN caching, compression (gzip/brotli), aur backend query optimization use karein.",
                severity = AuditSeverity.WARNING
            )
            responseTimeMs > 1200 -> findings += AuditFinding(
                category = "Performance",
                title = "Moderate response time (${responseTimeMs}ms)",
                detail = "Mobile users ke liye speed aur tez ho sakti hai.",
                fixHint = "Server TTFB aur caching headers optimize karein.",
                severity = AuditSeverity.INFO
            )
            else -> findings += AuditFinding(
                category = "Performance",
                title = "Fast response (${responseTimeMs}ms)",
                detail = "Server response time achha hai.",
                fixHint = "Speed maintain rakhein.",
                severity = AuditSeverity.PASS
            )
        }

        if (redirectCount >= 2) {
            findings += AuditFinding(
                category = "Performance",
                title = "$redirectCount redirects lage",
                detail = "Multiple redirect hops se mobile load slow hota hai.",
                fixHint = "Final canonical URL par direct single redirect rakhein.",
                severity = AuditSeverity.WARNING
            )
        }

        if (bodySizeBytes >= MAX_BODY_BYTES) {
            findings += AuditFinding(
                category = "Performance",
                title = "HTML page kaafi heavy hai (>${MAX_BODY_BYTES / 1024}KB)",
                detail = "Bade inline scripts/styles ya bloated DOM se load time badhta hai.",
                fixHint = "Inline CSS/JS minify ya external lazy-loaded files mein shift karein.",
                severity = AuditSeverity.WARNING
            )
        }

        // 5. HTML / SEO / Accessibility checks (when HTML present)
        val isHtml = contentType.contains("html") || html.contains("<html", ignoreCase = true) || html.contains("<body", ignoreCase = true)
        if (isHtml && html.isNotBlank()) {
            val title = extractPageTitle(html)
            if (title.isBlank()) {
                findings += AuditFinding(
                    category = "SEO",
                    title = "<title> tag missing ya empty hai",
                    detail = "Browser tab aur Google search ke liye page title zaroori hai.",
                    fixHint = "<head> mein descriptive <title>Page Name</title> add karein.",
                    severity = AuditSeverity.WARNING
                )
            }

            if (!Regex("<meta[^>]+name=[\"']description[\"']", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
                findings += AuditFinding(
                    category = "SEO",
                    title = "Meta description missing hai",
                    detail = "Search results mein summary dikhane ke liye meta description nahi mila.",
                    fixHint = "<meta name=\"description\" content=\"Short summary of this page\"> add karein.",
                    severity = AuditSeverity.INFO
                )
            }

            if (!Regex("<meta[^>]+name=[\"']viewport[\"']", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
                findings += AuditFinding(
                    category = "Mobile",
                    title = "Viewport meta tag missing hai",
                    detail = "Mobile screen par layout zoomed-out ya broken dikh sakta hai.",
                    fixHint = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"> add karein.",
                    severity = AuditSeverity.WARNING
                )
            }

            if (!Regex("<html[^>]+lang=[\"'][^\"']+[\"']", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
                findings += AuditFinding(
                    category = "Accessibility",
                    title = "HTML lang attribute missing",
                    detail = "Screen readers ko page ki language pata nahi chalegi.",
                    fixHint = "<html lang=\"en\"> ya appropriate language code set karein.",
                    severity = AuditSeverity.INFO
                )
            }

            val imgTags = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).toList()
            val missingAltCount = imgTags.count { !Regex("\\balt\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(it.value) }
            if (missingAltCount > 0) {
                findings += AuditFinding(
                    category = "Accessibility",
                    title = "$missingAltCount image(s) mein alt text missing",
                    detail = "Total ${imgTags.size} images mein se $missingAltCount par alt attribute nahi mila.",
                    fixHint = "Har <img> tag par meaningful alt=\"...\" (ya decorative ke liye alt=\"\") lagayein.",
                    severity = AuditSeverity.WARNING
                )
            }

            val h1Count = Regex("<h1\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).count()
            if (h1Count == 0) {
                findings += AuditFinding(
                    category = "SEO",
                    title = "<h1> heading missing hai",
                    detail = "Page ka main heading <h1> nahi mila.",
                    fixHint = "Har page par ek clear <h1> main title rakhein.",
                    severity = AuditSeverity.INFO
                )
            } else if (h1Count > 1) {
                findings += AuditFinding(
                    category = "SEO",
                    title = "Multiple <h1> tags ($h1Count mile)",
                    detail = "Best practice ke mutabik ek page par aam taur par 1 hi main <h1> hota hai.",
                    fixHint = "Sub-headings ke liye <h2> ya <h3> use karein.",
                    severity = AuditSeverity.INFO
                )
            }

            if (isHttps) {
                val mixedContentCount = Regex("(?:src|href)=[\"']http://[^\"']+[\"']", RegexOption.IGNORE_CASE)
                    .findAll(html)
                    .count { match ->
                        // Ignore plain external anchor links (href); focus on src resources
                        match.value.startsWith("src=", ignoreCase = true)
                    }
                if (mixedContentCount > 0) {
                    findings += AuditFinding(
                        category = "Security",
                        title = "Mixed content detected ($mixedContentCount HTTP resource)",
                        detail = "HTTPS page par insecure http:// images/scripts load ho rahe hain.",
                        fixHint = "Saare resource src URLs ko https:// mein update karein.",
                        severity = AuditSeverity.CRITICAL
                    )
                }
            }

            val emptyLinkCount = Regex("<a\\b[^>]*href=[\"'](?:#|\\s*)[\"'][^>]*>", RegexOption.IGNORE_CASE)
                .findAll(html).count()
            if (emptyLinkCount >= 3) {
                findings += AuditFinding(
                    category = "Bugs",
                    title = "$emptyLinkCount placeholder/empty links (href=\"#\")",
                    detail = "Kaafi links dead ya placeholder lag rahe hain.",
                    fixHint = "Har <a> link par sahi destination URL lagayein ya button ke liye <button> use karein.",
                    severity = AuditSeverity.INFO
                )
            }
        }

        return findings
    }
}
