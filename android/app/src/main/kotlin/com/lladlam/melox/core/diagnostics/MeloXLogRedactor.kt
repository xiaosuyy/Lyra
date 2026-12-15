package com.lladlam.melox.core.diagnostics

/**
 * Single redaction pass for anything that leaves the device as text:
 * log export/preview, crash reports, ANR/exit reports.
 *
 * The previous redactor lived as a private helper in SettingsScreen and only
 * covered `key=value`, `Bearer …`, URL userinfo and whole http(s) query
 * strings. It missed, among others:
 *  - JSON form: `"Cookie": "MUSIC_U=…; __csrf=…"` (value stopped at `;`/space)
 *  - `Authorization: Basic …` / `Digest …` (only Bearer was covered)
 *  - path-embedded signatures: `https://cdn/…/<32-hex>/song.mp3`,
 *    `…/sign/<value>/…` (query was stripped, path was kept verbatim)
 *  - `melox://song/123?title=…&artist=…` links (not http, so untouched;
 *    titles/artists are listening-history data)
 *  - query auth params outside a full URL (`token=…&sign=…` fragments)
 *
 *  - LAN pairing PINs and bare `key=` / unlabelled MCP tokens
 *  - `melox-lan://` relay URIs (bearer token in the query) and
 *    `content://` / `file://` / bare filesystem paths (readable file names
 *    are listening-history data)
 *  - NAS/WebDAV hosts: private IPs, `.local`-style names and `/dav/` paths
 *    keep neither host nor readable path segments
 *
 * Header/digest values stop before a recognisable log tail
 * (`status=…`, `code=…`, ` | …`) so redaction does not eat the rest of
 * the line; everything else errs on the side of eating too much.
 */
object MeloXLogRedactor {

    private const val REDACTED = "<redacted>"

    /**
     * Key names whose value is a credential wherever it appears. Affixes must
     * be separator- or camelCase-delimited so ordinary words that merely
     * contain a sensitive substring (`design=`, `signal=`, `assigned=`) are
     * not redacted, while `cookieHeader=`, `x-api-key:`, `auth_token=` are.
     */
    private const val SENSITIVE_KEY =
        "(?:(?:[A-Za-z0-9]+[_-])*(?:cookie|authorization|password|passwd|secret|credential|" +
            "api[_-]?key|apiKey|access[_-]?key|access[_-]?token|accessToken|" +
            "refresh[_-]?token|refreshToken|auth[_-]?token|authToken|" +
            "private[_-]?key|privateKey|secret[_-]?key|secretKey|" +
            "encryption[_-]?key|encryptionKey|pairing[_-]?code|pairingCode|pin|key|" +
            "session[_-]?id|sessionId|session|csrf|music_u|music_a|signature|sign|token)" +
            "(?:[_-][A-Za-z0-9]+|(?-i:[A-Z])[A-Za-z0-9]*)?)"

    // "Cookie": "a=b; c=d"  /  'token': '…'  (escaped quotes inside the value)
    private val JsonQuoted = Regex(
        "(?i)([\"']$SENSITIVE_KEY[\"']\\s*:\\s*)\"(?:\\\\.|[^\"\\\\])*\"",
    )
    private val JsonSingleQuoted = Regex(
        "(?i)([\"']$SENSITIVE_KEY[\"']\\s*:\\s*)'(?:\\\\.|[^'\\\\])*'",
    )
    // "token": 123456 / "sign": true — unquoted JSON scalar. The lookahead
    // keeps it from re-matching (and unquoting) values already redacted above.
    private val JsonScalar = Regex(
        "(?i)([\"']$SENSITIVE_KEY[\"']\\s*:\\s*)(?![\"'])[^\\s,\\]}]+",
    )

    // Cookie:/Authorization:/Set-Cookie: headers and cookie=<redacted>
    // assignments: the value runs to end of line (cookies contain "; "),
    // but stops before a recognisable log tail (status=/code=/… or " | ")
    // and at a closing brace that ends a JSON/map dump.
    // Header values may contain quoted strings (Digest username="…",
    // response="…"): consume quoted segments whole. The tail for these two
    // patterns must not treat a quote as a stop either — a lazy value would
    // halt right before username="…" and leak the rest. JSON-quoted forms
    // are already redacted above, so over-eating past a stray quote here is
    // the safe direction.
    private const val HEADER_VALUE =
        "(?:[^\"'\\n}]|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')*?"
    private const val HEADER_TAIL =
        "(?=\\s+(?:status|code|result|error|elapsed|duration|took)\\s*[=:]|\\s+\\|\\s|[\\n}]|$)"

    private val HeaderLine = Regex(
        "(?i)\\b((?:[A-Za-z0-9]+[_-])*(?:cookie|authorization)" +
            "(?:[_-][A-Za-z0-9]+|(?-i:[A-Z])[A-Za-z0-9]*)?\\s*[:=]\\s*)$HEADER_VALUE$HEADER_TAIL",
    )

    private val AuthScheme = Regex(
        "(?i)\\b(Bearer|Basic)\\s+[^\\s\"',;\\]}]+",
    )

    // Digest carries username/realm/nonce/response=… params; eat them all,
    // but keep a recognisable log tail.
    private val DigestAuth = Regex("(?i)\\b(Digest)\\s+$HEADER_VALUE$HEADER_TAIL")

    // melox:// links carry song id + title/artist in the query and
    // melox-lan:// relay URIs carry a bearer token; drop the lot.
    private val MeloXLink = Regex("(?i)\\b(melox(?:[-+][a-z0-9]+)?)://[^\\s\"'<>\\])}]+")

    // content:// paths embed readable document names; keep the provider
    // authority (a package name) and drop path + query.
    private val ContentUri = Regex("(?i)\\bcontent://([^\\s\"'<>\\])}/]+)(?:/[^\\s\"'<>\\])}]*)?")

    private val Url = Regex("(?i)\\b(?:https?|wss?|ftp|file)://[^\\s\"'<>\\])}]+")

    // key=value / key: value outside JSON/headers (incl. bare query fragments).
    private val KeyValue = Regex(
        "(?i)\\b($SENSITIVE_KEY\\s*[:=]\\s*)[^\\s,;&\"'\\]}]+",
    )

    // JWTs and other three-part base64url tokens, wherever they appear.
    private val Jwt = Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}\\b")

    // WebDAV/NAS server address lines (host itself can identify a home NAS).
    private val WebDavAddress = Regex(
        "(?i)((?:webdav|nas|nextcloud)[^\\n]*?(?:url|server|host|address|endpoint|地址)\\s*[:=]\\s*)\\S+",
    )
    private val NasAddress = Regex("(?i)\\b((?:webdav|nas)\\s*[:=]\\s*)\\S+")

    // Bare labelled secrets with no '=': "MCP token abc123…", "PIN is 123456".
    private val BareToken = Regex("(?i)\\b((?:mcp\\s+)?token\\s+)([A-Za-z0-9][A-Za-z0-9_-]{7,})")
    private val PinCode = Regex(
        "(?i)\\b((?:pin|pairing\\s*code|验证码)\\s*(?:is\\s+|[:=]\\s*)?)\\d{4,8}\\b",
    )

    // Bare private-network hosts (no scheme): 192.168.1.10:5005/music/…,
    // nas.local:5006/dav/… — host and readable path both go.
    private val BarePrivateHost = Regex(
        "(?i)\\b(?:(?:10|127)\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}" +
            "|192\\.168\\.\\d{1,3}\\.\\d{1,3}" +
            "|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}" +
            "|169\\.254\\.\\d{1,3}\\.\\d{1,3}" +
            "|[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:local|lan|home|internal|intranet))" +
            "(?::\\d{1,5})?(?:/[^\\s\"'<>\\])}]*)?",
    )

    // Bare filesystem paths: /storage/emulated/0/Music/<readable name>.flac
    private val QuotedPath = Regex(
        "(?i)([\"'])/(?:storage|sdcard|data|mnt|home|users|private|var)/[^\"'\\n]*\\1",
    )
    private val BarePath = Regex(
        "(?i)(?<![\\w/.-])/(?:storage|sdcard|data|mnt|home|users)/[^\\s\"'<>\\])},;]+",
    )

    private val PathKeyword = setOf(
        "sign", "signature", "token", "auth", "key", "secret", "expires",
        "expire", "credential", "session", "ticket", "access",
    )

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var text = raw
        text = JsonQuoted.replace(text) { it.groupValues[1] + "\"$REDACTED\"" }
        text = JsonSingleQuoted.replace(text) { it.groupValues[1] + "'$REDACTED'" }
        text = JsonScalar.replace(text) { it.groupValues[1] + REDACTED }
        text = HeaderLine.replace(text) { it.groupValues[1] + REDACTED }
        text = AuthScheme.replace(text) { it.groupValues[1] + " " + REDACTED }
        text = DigestAuth.replace(text) { it.groupValues[1] + " " + REDACTED }
        text = MeloXLink.replace(text) { it.groupValues[1] + "://$REDACTED" }
        text = ContentUri.replace(text) { "content://" + it.groupValues[1] + "/$REDACTED" }
        text = Url.replace(text) { redactUrl(it.value) }
        text = KeyValue.replace(text) { it.groupValues[1] + REDACTED }
        text = Jwt.replace(text, REDACTED)
        text = WebDavAddress.replace(text) { it.groupValues[1] + REDACTED }
        text = NasAddress.replace(text) { it.groupValues[1] + REDACTED }
        text = BareToken.replace(text) { match ->
            val value = match.groupValues[2]
            // Only redact values that look like tokens, so prose such as
            // "token persisted" / "token could not be saved" survives.
            if (value.any { it.isDigit() } || value.any { it == '-' || it == '_' } || value.length >= 20) {
                match.groupValues[1] + REDACTED
            } else {
                match.value
            }
        }
        text = PinCode.replace(text) { it.groupValues[1] + REDACTED }
        text = BarePrivateHost.replace(text, REDACTED)
        text = QuotedPath.replace(text) { match ->
            val quote = match.groupValues[1]
            quote + REDACTED + extensionOf(match.value.trim(quote.first())) + quote
        }
        text = BarePath.replace(text) { REDACTED + extensionOf(it.value) }
        return text
    }

    /**
     * Keep scheme + host + recognisable path shape for diagnosis; drop
     * userinfo, the whole query/fragment, and any path segment that looks
     * like an embedded signature/token.
     */
    private fun redactUrl(url: String): String {
        // Trailing sentence punctuation is not part of the URL.
        val trailing = url.takeLastWhile { it in ".,;:!?)" }
        val core = url.dropLast(trailing.length)
        val schemeEnd = core.indexOf("://")
        if (schemeEnd < 0) return REDACTED + trailing
        val scheme = core.substring(0, schemeEnd)
        var rest = core.substring(schemeEnd + 3)
        // Query/fragment: signatures and auth params live here; drop whole.
        val queryStart = rest.indexOfFirst { it == '?' || it == '#' }
        val hadQuery = queryStart >= 0
        if (hadQuery) rest = rest.substring(0, queryStart)
        // Userinfo: scheme://user:pass@host
        val pathStart = rest.indexOf('/')
        val authority = if (pathStart >= 0) rest.substring(0, pathStart) else rest
        val path = if (pathStart >= 0) rest.substring(pathStart) else ""
        val host = authority.substringAfterLast('@')
        val userinfo = if ('@' in authority) "$REDACTED@" else ""
        // A home NAS/WebDAV endpoint: private or local host, a /dav/ path,
        // or a file:// URL. Neither the host nor readable path segments
        // (folder and track names) survive.
        val privateEndpoint = scheme.equals("file", ignoreCase = true) ||
            isPrivateHost(host) ||
            path.split('/').any { it.equals("dav", true) || it.equals("webdav", true) }
        return buildString {
            append(scheme).append("://").append(userinfo)
            append(if (privateEndpoint && host.isNotEmpty()) REDACTED else host)
            append(if (privateEndpoint) redactWholePath(path) else redactPath(path))
            if (hadQuery) append("?").append(REDACTED)
            append(trailing)
        }
    }

    private fun isPrivateHost(hostPort: String): Boolean {
        val host = hostPort.substringBefore(':').trim('[', ']').lowercase()
        if (host.isEmpty() || host == "localhost") return true
        if (!host.contains('.') && !host.contains(':')) return true // single-label LAN name
        if (listOf(".local", ".lan", ".home", ".internal", ".intranet").any { host.endsWith(it) }) {
            return true
        }
        if (host == "::1" || host.startsWith("fe80:") || host.startsWith("fd") || host.startsWith("fc")) {
            return true
        }
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4) return false
        return octets[0] == 10 || octets[0] == 127 ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 169 && octets[1] == 254)
    }

    /** Every segment goes; only a short file extension is kept. */
    private fun redactWholePath(path: String): String {
        if (path.isEmpty() || path == "/") return path
        return "/$REDACTED" + extensionOf(path.substringAfterLast('/'))
    }

    private fun redactPath(path: String): String {
        if (path.isEmpty()) return path
        val segments = path.split('/')
        return segments.mapIndexed { index, segment ->
            val previous = segments.getOrNull(index - 1)?.lowercase()
            when {
                segment.isEmpty() -> segment
                previous in PathKeyword -> REDACTED
                segment.lowercase() in PathKeyword -> segment
                looksLikeSignature(segment) -> REDACTED + extensionOf(segment)
                else -> segment
            }
        }.joinToString("/")
    }

    /**
     * A path segment is treated as an embedded signature when its stem is a
     * long opaque token: ≥20 chars mixing letters and digits (hex/base64url
     * signatures, signed-CDN hashes), or ≥32 chars of pure hex/base64.
     * Short ids and readable slugs survive for diagnosis.
     */
    private fun looksLikeSignature(segment: String): Boolean {
        val stem = segment.substringBefore('.')
        if (stem.length < 20) return false
        if (!stem.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '+' || it == '=' || it == '~' }) {
            return false
        }
        val hasDigit = stem.any { it.isDigit() }
        val hasLetter = stem.any { it.isLetter() }
        if (hasDigit && hasLetter) return true
        return stem.length >= 32 && (hasDigit || hasLetter)
    }

    private fun extensionOf(segment: String): String {
        val dot = segment.lastIndexOf('.')
        if (dot <= 0) return ""
        val ext = segment.substring(dot)
        // Only keep short, plain extensions (.mp3, .flac, .m3u8 …).
        return if (ext.length in 2..6 && ext.drop(1).all { it.isLetterOrDigit() }) ext else ""
    }
}
