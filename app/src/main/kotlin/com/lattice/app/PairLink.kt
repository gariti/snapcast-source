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
        /** LAN addresses, in order; raced against the tailnet name on every reconnect. Private ranges only. */
        val lan: List<String>,
        val vrfyPort: Int,
        /** `lan` entries dropped because they are not in a private range: shown, never dialled. */
        val ignored: List<String> = emptyList(),
    ) {
        /** Every address the verifier tries, tailnet first. */
        val candidates: List<String> get() = (listOf(tailnetHost) + lan).filter { it.isNotEmpty() }.distinct()
    }

    /** What is stored now. An empty [code] means not paired (the host may still hold the default). */
    data class Stored(val code: String, val host: String, val lan: List<String> = emptyList())

    enum class Reason { NotPairLink, MissingCode, BadCode, NoHost, BadHost, BadPort }

    sealed interface Decision {
        /** The link is what is already stored: say so, change nothing. */
        data class NoOp(val host: String) : Decision
        /** Not acted on; the status line says why. */
        data class Refuse(val reason: Reason, val detail: String = "") : Decision
        /** Nothing stored yet: ask "Pair with <host>?". */
        data class ConfirmFirst(val link: Link) : Decision
        /**
         * Already paired: ask, in red, whether to replace [oldHost] with the
         * link's host. [codeChanges] / [lanChanges] say what differs, so a link
         * to the SAME host still says plainly that the pairing code changes.
         */
        data class ConfirmReplace(
            val oldHost: String, val link: Link,
            val codeChanges: Boolean = true, val lanChanges: Boolean = false,
        ) : Decision {
            val sameHost: Boolean get() = oldHost == link.host
        }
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
        val lanAll = if (lanRaw.isEmpty()) emptyList() else lanRaw.split(',')
        for (l in lanAll) if (!validHost(l)) return Parsed.Bad(Reason.BadHost, l)
        // A LAN fallback is dialled without a question of its own, so only
        // addresses that cannot be somebody else's server on the internet count.
        val (lan, ignored) = lanAll.distinct().partition { privateAddress(it) }
        val primary = ts.ifEmpty { lan.firstOrNull() ?: "" }
        if (primary.isEmpty()) return Parsed.Bad(Reason.NoHost)

        val vrfyRaw = params["vrfy"]
        val vrfy = if (vrfyRaw == null) MainActivity.DEFAULT_VRFY_PORT
        else vrfyRaw.toIntOrNull()?.takeIf { it in 1..65535 } ?: return Parsed.Bad(Reason.BadPort, vrfyRaw)

        return Parsed.Ok(Link(code, primary, ts, lan, vrfy, ignored))
    }

    /** The whole judgement: the link against what is stored. */
    fun decide(raw: String?, stored: Stored): Decision = when (val p = parse(raw)) {
        is Parsed.Bad -> Decision.Refuse(p.reason, p.detail)
        is Parsed.Ok -> decide(p.link, stored)
    }

    fun decide(link: Link, stored: Stored): Decision {
        val storedCode = PairingCrypto.normalize(stored.code)
        val codeChanges = storedCode != link.code
        val lanChanges = stored.lan.toSet() != link.lan.toSet()
        return when {
            storedCode.isEmpty() -> Decision.ConfirmFirst(link)
            !codeChanges && !lanChanges && stored.host == link.host -> Decision.NoOp(link.host)
            else -> Decision.ConfirmReplace(stored.host, link, codeChanges, lanChanges)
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

    /**
     * A LAN fallback the phone may dial unasked: an IP literal in a private
     * (10/8, 172.16/12, 192.168/16), link-local (169.254/16, fe80::/10),
     * CGNAT / tailnet (100.64/10) or ULA (fc00::/7) range. Names never count.
     */
    fun privateAddress(a: String): Boolean {
        ipv4(a)?.let { (o0, o1) ->
            return o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168) ||
                (o0 == 169 && o1 == 254) || (o0 == 100 && o1 in 64..127)
        }
        val first = ipv6FirstHextet(a) ?: return false
        return (first and 0xFE00) == 0xFC00 || (first and 0xFFC0) == 0xFE80
    }

    /** The first two octets of a dotted-quad IPv4 literal, or null. */
    private fun ipv4(a: String): Pair<Int, Int>? {
        val parts = a.split('.')
        if (parts.size != 4) return null
        val n = parts.map { p ->
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            p.toInt().takeIf { it <= 255 } ?: return null
        }
        return n[0] to n[1]
    }

    /** The first 16 bits of a well-formed IPv6 literal, or null. */
    private fun ipv6FirstHextet(a: String): Int? {
        if (':' !in a || '.' in a) return null
        val halves = a.split("::")
        if (halves.size > 2) return null
        val groups = halves.map { h -> if (h.isEmpty()) emptyList() else h.split(':') }
        val all = groups.flatten()
        if (all.any { g -> g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }) return null
        if (halves.size == 1 && all.size != 8) return null
        if (halves.size == 2 && all.size > 7) return null
        return if (groups[0].isEmpty()) 0 else groups[0][0].toInt(16)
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

    /** A decision as staged, with the id the dialog that drew it answers to. */
    data class Staged(val id: Long, val decision: PairLinks.Decision)

    val staged = kotlinx.coroutines.flow.MutableStateFlow<Staged?>(null)
    /** Set when a link's outcome should be shown on the pairing card (the paired app opens it). */
    val notice = kotlinx.coroutines.flow.MutableStateFlow(false)

    private var nextId = 1L
    private var backgroundedAt = 0L

    /** Whether an ask is up: while it is, every new link is ignored. */
    val busy: Boolean get() = staged.value != null

    /**
     * Stage [d] for the ask. Returns null, leaving the open ask untouched,
     * when one is already staged: a second link never swaps the question under
     * the person's thumb.
     */
    @Synchronized
    fun stage(d: PairLinks.Decision): Staged? {
        if (staged.value != null) return null
        return Staged(nextId++, d).also { staged.value = it }
    }

    /** Replace the staged ask [id] with a new question (a new id: the old answer cannot approve it). */
    @Synchronized
    fun restage(id: Long, d: PairLinks.Decision): Staged? {
        if (staged.value?.id != id) return null
        return Staged(nextId++, d).also { staged.value = it }
    }

    /** The answer to ask [id]: its decision if that is still what is staged (and it is consumed), else null. */
    @Synchronized
    fun take(id: Long): PairLinks.Decision? {
        val s = staged.value ?: return null
        if (s.id != id) return null
        staged.value = null
        return s.decision
    }

    /** Cancel ask [id] (only that one). */
    @Synchronized
    fun cancel(id: Long) { if (staged.value?.id == id) staged.value = null }

    @Synchronized
    fun clear() { staged.value = null }

    fun onBackground(now: Long) { backgroundedAt = now }
    fun onForeground(now: Long) {
        if (staged.value != null && backgroundedAt > 0 && isStale(backgroundedAt, now)) clear()
        backgroundedAt = 0
    }

    fun isStale(backgroundedAt: Long, now: Long) = now - backgroundedAt > STALE_MS
}
