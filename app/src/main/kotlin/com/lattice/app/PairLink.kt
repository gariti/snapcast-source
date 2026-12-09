package com.lattice.app

/**
 * A `lattice://pair?v=1&code=…&host=<magicdns>&lan=<ip>[,<ip>]&vrfy=<port>`
 * link, parsed and judged WITHOUT touching anything.
 *
 * The link arrives through an exported, BROWSABLE intent filter: any app, or a
 * link on any web page, can fire it. So a link never changes the stored
 * pairing by itself; [decide] says what the activity may do with it (nothing,
 * refuse, or ASK), and only the person's answer to the ask applies it.
 *
 * Pure Kotlin (no android.net.Uri) so the JVM tests can run every branch.
 */
object PairLinks {

    /** A link that passed validation: exactly what would be stored and dialled. */
    data class Link(
        /** The normalized pairing code (what the HMAC is keyed on). */
        val code: String,
        /** The primary host: the tailnet name, or the first LAN address when there is none. */
        val host: String,
        /** The tailnet name as given (may be empty). */
        val tailnetHost: String,
        /** LAN addresses, in order; raced against the tailnet name on every reconnect. */
        val lan: List<String>,
        val vrfyPort: Int,
    ) {
        /** Every address the verifier tries, tailnet first. */
        val candidates: List<String> get() = (listOf(tailnetHost) + lan).filter { it.isNotEmpty() }.distinct()
    }

    /** What is stored now. An empty [code] means not paired (the host may still hold the default). */
    data class Stored(val code: String, val host: String)

    enum class Reason { NotPairLink, MissingCode, BadCode, NoHost, BadHost, BadPort }

    sealed interface Decision {
        /** The link is what is already stored: say so, change nothing. */
        data class NoOp(val host: String) : Decision
        /** Not acted on; the status line says why. */
        data class Refuse(val reason: Reason, val detail: String = "") : Decision
        /** Nothing stored yet: ask "Pair with <host>?". */
        data class ConfirmFirst(val link: Link) : Decision
        /** Already paired elsewhere: ask, in red, whether to replace [oldHost] with the link's host. */
        data class ConfirmReplace(val oldHost: String, val link: Link) : Decision
    }

    /** The code is 16 base32 characters (as [PairingState.complete] requires of a typed one). */
    const val CODE_LEN = 16
    private const val MAX_HOST = 253

    sealed interface Parsed {
        data class Ok(val link: Link) : Parsed
        data class Bad(val reason: Reason, val detail: String = "") : Parsed
    }

    /** Parse the raw link string (the intent's `dataString`). */
    fun parse(raw: String?): Parsed {
        if (raw == null) return Parsed.Bad(Reason.NotPairLink)
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd < 0) return Parsed.Bad(Reason.NotPairLink)
        val scheme = raw.substring(0, schemeEnd)
        val rest = raw.substring(schemeEnd + 3)
        val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
        if (!scheme.equals("lattice", ignoreCase = true) || !authority.equals("pair", ignoreCase = true)) {
            return Parsed.Bad(Reason.NotPairLink)
        }
        val afterAuth = rest.substring(authority.length)
        val path = afterAuth.takeWhile { it != '?' && it != '#' }
        if (path.isNotEmpty() && path != "/") return Parsed.Bad(Reason.NotPairLink)
        val query = afterAuth.substringAfter('?', "").substringBefore('#')
        val params = query(query) ?: return Parsed.Bad(Reason.BadHost, "bad escape")

        val rawCode = params["code"] ?: ""
        if (rawCode.isEmpty()) return Parsed.Bad(Reason.MissingCode)
        val code = PairingCrypto.normalize(rawCode)
        if (code.length < CODE_LEN) return Parsed.Bad(Reason.BadCode)

        val ts = params["host"] ?: ""
        if (ts.isNotEmpty() && !validHost(ts)) return Parsed.Bad(Reason.BadHost, ts)
        val lanRaw = params["lan"] ?: ""
        val lan = if (lanRaw.isEmpty()) emptyList() else lanRaw.split(',')
        for (l in lan) if (!validHost(l)) return Parsed.Bad(Reason.BadHost, l)
        val primary = ts.ifEmpty { lan.firstOrNull() ?: "" }
        if (primary.isEmpty()) return Parsed.Bad(Reason.NoHost)

        val vrfyRaw = params["vrfy"]
        val vrfy = if (vrfyRaw == null) MainActivity.DEFAULT_VRFY_PORT
        else vrfyRaw.toIntOrNull()?.takeIf { it in 1..65535 } ?: return Parsed.Bad(Reason.BadPort, vrfyRaw)

        return Parsed.Ok(Link(code, primary, ts, lan.distinct(), vrfy))
    }

    /** The whole judgement: the link against what is stored. */
    fun decide(raw: String?, stored: Stored): Decision = when (val p = parse(raw)) {
        is Parsed.Bad -> Decision.Refuse(p.reason, p.detail)
        is Parsed.Ok -> decide(p.link, stored)
    }

    fun decide(link: Link, stored: Stored): Decision {
        val storedCode = PairingCrypto.normalize(stored.code)
        return when {
            storedCode.isEmpty() -> Decision.ConfirmFirst(link)
            storedCode == link.code && stored.host == link.host -> Decision.NoOp(link.host)
            else -> Decision.ConfirmReplace(stored.host, link)
        }
    }

    /**
     * A host name or an IP literal, shown and dialled exactly as written: no
     * whitespace, no control characters, nothing a name cannot hold. Nothing is
     * trimmed: what the dialog shows is what gets stored.
     */
    fun validHost(h: String): Boolean {
        if (h.isEmpty() || h.length > MAX_HOST) return false
        if (h.startsWith('-') || h.startsWith('.')) return false
        return h.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' || it == ':' }
    }

    /** First value wins for a repeated key (as Uri.getQueryParameter does); '+' stays '+'. Null on a bad escape. */
    private fun query(q: String): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        if (q.isEmpty()) return out
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val k = decode(part.substringBefore('=')) ?: return null
            val v = decode(part.substringAfter('=', "")) ?: return null
            if (k !in out) out[k] = v
        }
        return out
    }

    private fun decode(s: String): String? {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val h = s.substring(i + 1, i + 3)
                if (!h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                val hex = h.toInt(16)
                bytes.write(hex); i += 3
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++
            }
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }
}

/**
 * The one staged pairing, in memory only. Set by the activity when a link
 * asks, cleared by the answer, and dropped if the app spends more than
 * [STALE_MS] in the background (a link left asking is not a standing offer).
 */
object PairGate {
    const val STALE_MS = 2 * 60 * 1000L

    val staged = kotlinx.coroutines.flow.MutableStateFlow<PairLinks.Decision?>(null)
    /** Set when a link's outcome should be shown on the pairing card (the paired app opens it). */
    val notice = kotlinx.coroutines.flow.MutableStateFlow(false)

    private var backgroundedAt = 0L

    fun stage(d: PairLinks.Decision) { staged.value = d }
    fun clear() { staged.value = null }
    fun onBackground(now: Long) { backgroundedAt = now }
    fun onForeground(now: Long) {
        if (staged.value != null && backgroundedAt > 0 && isStale(backgroundedAt, now)) staged.value = null
        backgroundedAt = 0
    }

    fun isStale(backgroundedAt: Long, now: Long) = now - backgroundedAt > STALE_MS
}
