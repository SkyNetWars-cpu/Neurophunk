package com.example.core

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Central network security and URL validation helper:
 * - Blocks SSRF targets (loopback, private RFC1918, link-local, metadata, multicast, IPv6 local)
 *   for Web Research requests.
 * - Restricts schemes to HTTPS by default; allows HTTP only for explicitly verified local/LAN
 *   LLM server addresses (matching res/xml/network_security_config.xml).
 * - Enforces bounded redirects (re-validating each hop) and strict timeouts.
 * - Redacts secrets/tokens from diagnostic messages and logs.
 */
object NetworkSecurityHelper {

    const val MAX_REDIRECTS = 4
    const val DEFAULT_MAX_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MB

    private val secretPatterns = listOf(
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+"),
        Regex("(?i)(api[_-]?key[\"']?\\s*[:=]\\s*[\"']?)[^\\s\"'&,]+"),
        Regex("(?i)(token[\"']?\\s*[:=]\\s*[\"']?)[^\\s\"'&,]+"),
    )

    fun redactSecrets(text: String): String {
        var out = text
        for (regex in secretPatterns) {
            out = regex.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        }
        return out
    }

    /**
     * Validates a public web URL for Web Research (HTTPS/HTTP allowed only for public non-local IPs).
     * Rejects file://, content://, javascript:, localhost, private LAN, link-local, and cloud metadata IPs.
     */
    fun validatePublicResearchUrl(
        rawUrl: String,
        resolveDns: Boolean = true,
    ): Result<String> = runCatching {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "URL не может быть пустым." }

        val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val uri = URI(candidate)
        val scheme = uri.scheme?.lowercase() ?: error("Не указан протокол URL.")
        require(scheme == "https" || scheme == "http") {
            "Запрещённый протокол: $scheme. Разрешены только https и http."
        }
        val host = uri.host?.lowercase()?.trim() ?: error("Некорректный хост в URL.")
        require(host.isNotBlank()) { "Отсутствует имя хоста." }
        require(!isForbiddenHostname(host)) {
            "Заблокирован локальный или служебный адрес: $host"
        }

        if (resolveDns) {
            val addresses = InetAddress.getAllByName(host)
            for (addr in addresses) {
                require(!isPrivateOrReservedIp(addr)) {
                    "Заблокирован внутренний/зарезервированный IP для Web Research: ${addr.hostAddress}"
                }
            }
        } else {
            // Even without DNS, reject raw literal private IPs
            val literal = parseLiteralIp(host)
            if (literal != null) {
                require(!isPrivateOrReservedIp(literal)) {
                    "Заблокирован внутренний/зарезервированный IP для Web Research: $host"
                }
            }
        }

        URI(scheme, uri.authority, uri.path?.ifBlank { "/" }, uri.query, null).toString()
    }

    /**
     * Validates an external LLM server URL (HTTPS preferred; HTTP permitted strictly for loopback/LAN).
     */
    fun validateLlmServerUrl(rawUrl: String): Result<String> = runCatching {
        val clean = rawUrl.trim().trimEnd('/')
        val uri = URI(clean)
        val scheme = uri.scheme?.lowercase() ?: error("Укажите http:// или https://")
        val host = uri.host?.lowercase() ?: error("Некорректный хост сервера")
        require(scheme == "https" || scheme == "http") {
            "Недопустимый протокол: $scheme"
        }
        if (scheme == "http") {
            val isLocalLan = isLocalLanOrLoopbackHost(host)
            require(isLocalLan) {
                "HTTP без шифрования разрешён только для локального сервера (localhost / 10.x / 172.16-31.x / 192.168.x / *.local). Для удалённых хостов используйте HTTPS."
            }
        }
        clean
    }

    fun isLocalLanOrLoopbackHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2" || h.endsWith(".local")) {
            return true
        }
        val literal = parseLiteralIp(h) ?: return false
        return literal.isLoopbackAddress || literal.isSiteLocalAddress || literal.isLinkLocalAddress
    }

    fun isForbiddenHostname(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        return h == "localhost" ||
            h == "localhost.localdomain" ||
            h.endsWith(".local") ||
            h.endsWith(".internal") ||
            h == "metadata.google.internal" ||
            h == "0.0.0.0" ||
            h == "::1" ||
            h == "169.254.169.254"
    }

    fun isPrivateOrReservedIp(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) return true

        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            return b0 == 0 ||
                b0 == 10 ||
                b0 == 127 ||
                (b0 == 169 && b1 == 254) ||
                (b0 == 172 && b1 in 16..31) ||
                (b0 == 192 && b1 == 168) ||
                (b0 == 100 && b1 in 64..127) || // CGNAT
                b0 >= 224
        }
        if (addr is Inet6Address && bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            // Unique Local Address fc00::/7
            if ((b0 and 0xFE) == 0xFC) return true
        }
        return false
    }

    private fun parseLiteralIp(host: String): InetAddress? {
        val cleaned = host.trim('[', ']')
        val looksIpv4 = cleaned.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
        val looksIpv6 = cleaned.contains(':')
        if (!looksIpv4 && !looksIpv6) return null
        return runCatching { InetAddress.getByName(cleaned) }.getOrNull()
    }

    /**
     * OkHttp client for Web Research with manual redirect hop validation (SSRF guard),
     * strict timeouts, and no automatic unsafe redirects.
     */
    fun createSafeResearchClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(SafeRedirectInterceptor(maxRedirects = MAX_REDIRECTS))
            .build()
    }

    /**
     * OkHttp client for LLM server connections (timeouts tuned for streaming SSE).
     */
    fun createLlmServerClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    private class SafeRedirectInterceptor(private val maxRedirects: Int) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            var request = chain.request()
            var response = chain.proceed(request)
            var hops = 0
            while (response.isRedirect && hops < maxRedirects) {
                val location = response.header("Location") ?: break
                val nextUrl = request.url.resolve(location)?.toString() ?: break
                val validated = validatePublicResearchUrl(nextUrl, resolveDns = true)
                if (validated.isFailure) {
                    response.close()
                    throw java.io.IOException("Редирект заблокирован политикой безопасности: ${validated.exceptionOrNull()?.message}")
                }
                response.close()
                hops++
                request = request.newBuilder().url(validated.getOrThrow()).build()
                response = chain.proceed(request)
            }
            if (response.isRedirect && hops >= maxRedirects) {
                response.close()
                throw java.io.IOException("Превышен лимит перенаправлений ($maxRedirects)")
            }
            return response
        }
    }
}
