package dev.vklab.lab.web

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.UnknownHostException

/** Parse once with the transport's parser. Never send a request to a literal, local name,
 * arbitrary port or signed URL. Public HTTP links are opened over TLS, without a plaintext probe. */
object PublicAddress {
    private val authority = Regex("""(?i)^https?://([a-z0-9.-]+)(?::(80|443))?(?=[/?#]|$)""")
    private val label = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")
    private val reserved = setOf("local", "localdomain", "localhost", "internal", "intranet",
        "home", "lan", "corp", "arpa", "onion", "test", "invalid", "example", "alt")
    private val unsafe = Regex("""[\p{Cc}\p{Cf}\s\\]|%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)""", RegexOption.IGNORE_CASE)
    private val secret = Regex("""(?i)(?:api[_.-]?key|access[_.-]?key|password|passwd|secret|credential|signature|token|session|bearer|authorization|auth=|gh[pousr]_|github_pat_|sk-[a-z0-9_-]{12}|AKIA[A-Z0-9]{16}|(?<![\w+/-])[\w+/-]{12,}\.[\w+/-]{12,}\.[\w+/-]{12,})""")
    private val pathKey = Regex("""(?i)(?:^|[;?&])(token|access[_-]?token|api[_-]?key|access[_-]?key|secret|key|sig|signature|j?session(?:id)?|password|auth)=""")
    private val keyMaterial = Regex("""(?i)(?:gh[pousr]_|github_pat_|sk-[a-z0-9_-]{12}|(?:AKIA|ASIA)[A-Z0-9]{16}|AIza[\w-]{35}|(?<![\w+-])[\w+-]{12,}\.[\w+-]{12,}\.[\w+-]{12,})""")
    private val hidden = Regex("""[\p{Cc}\p{Cf}\\@]""")
    // Permit simple public document filters. Signed, redirected and arbitrary query strings
    // are deliberately unsupported even if the caller has granted access to a hostname.
    private val publicParams = setOf("v", "version", "lang", "hl", "locale", "page", "id", "tab", "view", "platform", "ref")
    private val param = Regex("""[a-zA-Z0-9._-]{1,48}""")

    @JvmStatic fun normalize(input: String): String? = parse(input)?.toString()

    internal fun parse(input: String): HttpUrl? {
        if (input.length !in 9..2048 || unsafe.containsMatchIn(input)) return null
        val match = authority.find(input) ?: return null
        val url = input.toHttpUrlOrNull() ?: return null
        if (url.host != match.groupValues[1].lowercase() || url.port != if (url.isHttps) 443 else 80) return null
        val parts = url.host.split('.')
        if (parts.size < 2 || url.host.length > 253 || parts.any { !label.matches(it) } ||
            parts.last().length < 2 || !parts.last().all { it in 'a'..'z' } ||
            parts.last() in reserved || "metadata" in parts || "localhost" in parts) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.querySize > 5) return null
        for (i in 0 until url.querySize) {
            if (url.queryParameterName(i) !in publicParams ||
                !param.matches(url.queryParameterValue(i) ?: "")) return null
        }
        if (url.pathSegments.any { hidden.containsMatchIn(it) || pathKey.containsMatchIn(it) ||
                    keyMaterial.containsMatchIn(it) || it.startsWith("https:", true) }) return null
        val filters = listOfNotNull(url.query, url.fragment).joinToString("&")
        if (secret.containsMatchIn(filters) || keyMaterial.containsMatchIn(filters) || hidden.containsMatchIn(filters)) return null
        return url.newBuilder().scheme("https").port(443).build()
    }

    // Referral metadata is validated independently of public search terms.
    private val searchText = Regex("""[\p{L}0-9 ._+#-]+""")
    private val address = Regex("""(?i)(?:\.\.|\.(?=\p{L})|\d+\s*\.\s*\d+\s*\.\s*\d+\s*\.|\d{7}|0x[\da-f]{6})""")
    private val identifier = Regex("""(?:[a-zA-Z0-9_-]{32}|[a-zA-Z0-9_-]{16,}\d[a-zA-Z0-9_-]{4,}|[a-z]+[A-Z][a-z]+[A-Z][a-z]+|[a-zA-Z]{7,}\d{3,})""")
    private val privateQuery = Regex("""(?i)(?:#(?:include|define)|(?:api|access)[ -]+key|account|username|private|(?:^| )(?:user|email|login|localhost|passphrase|cookie|ssh|sk|key)(?:[ ._-]|$)|账号|帐号|用户名|密码|口令|密钥|令牌|私钥|凭据|验证码|内网|私有|邮箱|手机号)""")
    // Search is not a browser form submission. Do not impose WebView input
    // limits, dictate vocabulary or reject SDK symbol names and quoted phrases.
    private val sensitiveSearch = Regex("""(?i)(?:[\p{Cc}\p{Cf}@\\]|://|\b(?:javascript|intent|file|content|data):|(?:^|\s)(?:/|[a-z]:[/\\])|(?:\.\.|(?<![\w-])[\w-]+)/[\w.-]+|\b[\w-]+\.(?:internal|local|lan|corp|cpp|cxx|cc|hpp|h|kt|java|json|zip|apk|log|ini|pem|key|env)\b|\b\d+(?:\.\d+){3}\b|#\s*(include|define)|[{}]|(?:^|\s)(?:localhost|user(?:name)?|account|email|login|cookie|passphrase)\b|账号|帐号|用户名|密码|口令|密钥|令牌|私钥|凭据|验证码|内网|邮箱|手机号|(?:api|access)[ -]+key|\b\d{7,}\b|\b(?!(?:vk|xr|gl|std)[a-z_])(?=[a-z0-9_-]*\d)[a-z0-9_-]{32,})""")
    @JvmStatic fun publicQuery(input: String): Boolean =
        input.isNotBlank() && !sensitiveSearch.containsMatchIn(input) &&
            !secret.containsMatchIn(input) && !keyMaterial.containsMatchIn(input)

    internal fun publicMetadata(input: String): Boolean =
        input == input.trim() &&
            input.matches(searchText) && input.any { it.isLetter() } &&
            !address.containsMatchIn(input) && !identifier.containsMatchIn(input) &&
            !privateQuery.containsMatchIn(input) &&
            !secret.containsMatchIn(input) && !keyMaterial.containsMatchIn(input)
}

/** This resolver supplies the actual socket candidates. No validation-only DNS lookup.
 * Fail closed on a mixed answer and never forward a special-use IPv4 or IPv6 address. */
internal class PublicDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty() || addresses.any { !public(it) }) throw ForbiddenAddress()
        return addresses
    }

    class ForbiddenAddress : UnknownHostException("Non-public address")

    companion object {
        private fun public(address: InetAddress): Boolean {
            val ip = address.address.map { it.toInt() and 255 }
            val (a, b, c, d) = ip
            if (ip.size == 16) {
                // Global unicast only. Exclude transition, protocol and documentation prefixes.
                return a in 0x20..0x3f &&
                    !(a == 0x20 && (b == 2 || b == 1 && (c < 2 || c == 0x0d && d == 0xb8))) &&
                    !(a == 0x3f && b == 0xff && c < 0x10)
            }
            return ip.size == 4 && a !in setOf(0, 10, 127) && a < 224 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 ||
                    b == 0 && c in setOf(0, 2) || b == 88 && c == 99 || b == 31 && c == 196 ||
                    b == 52 && c == 193 || b == 175 && c == 48)) &&
                !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                !(a == 203 && b == 0 && c == 113) && ip != listOf(168, 63, 129, 16)
        }
    }
}
