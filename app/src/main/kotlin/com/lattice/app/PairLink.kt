package com.lattice.app

/**
 * A `lattice://pair?v=1&code=…&host=<magicdns>&lan=<ip>[,<ip>]&vrfy=<port>`
 * link (a PSK pairing), or a `lattice://pair?v=2&otc=<CODE>&hk=<HOSTKID>&host=…&lan=…`
 * link (a device pairing: this phone's own key, the desk pinned by `hk`, the
 * one-time code spent on the first link; see [DeviceProto]), parsed and judged
 * WITHOUT touching anything.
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
        /** The normalized pairing code (what the HMAC is keyed on). Empty for a v=2 link. */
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
        /** v=2: the normalized one-time code, sent once in the first link's auth frame. */
        val otc: String = "",
        /** v=2: the desk's pinned key id (16 lowercase hex). Non-empty iff this is a device pairing. */
        val hk: String = "",
    ) {
        /** A v=2 link: pair by this phone's device key, not by a shared code. */
        val devicePaired: Boolean get() = hk.isNotEmpty()

        /** Every address the verifier tries, tailnet first. */
        val candidates: List<String> get() = (listOf(tailnetHost) + lan).filter { it.isNotEmpty() }.distinct()
    }

    /**
     * What is stored now. An empty [code] means not paired (the host may still
     * hold the default). [music] is the second desk this phone also sends its
     * music to (see [MusicDesk]), or null. [hk] is set when the desk is
     * device-paired instead ([DevicePairing]; then [code] is empty), with
     * [otc] the one-time code still pending, if any.
     */
    data class Stored(
        val code: String, val host: String, val lan: List<String> = emptyList(),
        val music: Stored? = null,
        val hk: String = "", val otc: String = "",
    ) {
        val paired: Boolean get() = PairingCrypto.normalize(code).isNotEmpty() || hk.isNotEmpty()
    }

    enum class Reason { NotPairLink, MissingCode, BadCode, NoHost, BadHost, BadPort, BadHostKey }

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
         *
         * [canAdd]: the link is ANOTHER desk, so the ask also offers to keep
         * [oldHost] and add the link's desk as the music desk (a second,
         * media-only link; see [MusicDesk]). Never for the paired desk itself.
         */
        data class ConfirmReplace(
            val oldHost: String, val link: Link,
            val codeChanges: Boolean = true, val lanChanges: Boolean = false,
            val canAdd: Boolean = false,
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

    /**
     * The dialler's own reading of a canonical address literal: true when it
     * parses [canonical] to exactly [bytes]. The Android call site passes
     * `InetAddresses.parseNumericAddress`; the JVM tests use the default.
     */
    fun interface Dialler { fun agrees(canonical: String, bytes: ByteArray): Boolean }
    val ANY_DIALLER = Dialler { _, _ -> true }

    /** Parse the raw link string (the intent's `dataString`). */
    fun parse(raw: String?, dialler: Dialler = ANY_DIALLER): Parsed {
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

        // v=2 is a device pairing; anything else reads as v=1, as it always has.
        val v2 = params["v"] == "2"
        var code = ""
        var otc = ""
        var hk = ""
        if (v2) {
            val rawOtc = params["otc"] ?: ""
            if (rawOtc.isEmpty()) return Parsed.Bad(Reason.MissingCode)
            otc = PairingCrypto.normalize(rawOtc)
            if (otc.length != DeviceProto.OTC_LEN) return Parsed.Bad(Reason.BadCode)
            hk = (params["hk"] ?: "").lowercase()
            if (!DeviceProto.validKid(hk)) return Parsed.Bad(Reason.BadHostKey, params["hk"] ?: "")
        } else {
            val rawCode = params["code"] ?: ""
            if (rawCode.isEmpty()) return Parsed.Bad(Reason.MissingCode)
            code = PairingCrypto.normalize(rawCode)
            if (code.length < CODE_LEN) return Parsed.Bad(Reason.BadCode)
        }

        val ts = params["host"] ?: ""
        if (ts.isNotEmpty() && !validHost(ts)) return Parsed.Bad(Reason.BadHost, ts)
        val lanRaw = params["lan"] ?: ""
        val lanAll = if (lanRaw.isEmpty()) emptyList() else lanRaw.split(',')
        for (l in lanAll) if (!validHost(l)) return Parsed.Bad(Reason.BadHost, l)
        // A LAN fallback is dialled without a question of its own, so only
        // addresses that cannot be somebody else's server on the internet count.
        // Each entry is read as a canonical literal (no leading zeros, no octal or
        // hex or integer IPv4 forms, no IPv6 zone), range-checked on the parsed
        // bytes, cross-checked with the dialler's own parser, and stored and
        // dialled in its canonical spelling, never as written.
        val lan = mutableListOf<String>()
        val ignored = mutableListOf<String>()
        for (l in lanAll.distinct()) {
            val c = canonicalPrivate(l, dialler)
            if (c != null) { if (c !in lan) lan += c } else ignored += l
        }
        val primary = ts.ifEmpty { lan.firstOrNull() ?: "" }
        if (primary.isEmpty()) return Parsed.Bad(Reason.NoHost)

        val vrfyRaw = params["vrfy"]
        val vrfy = if (vrfyRaw == null) MainActivity.DEFAULT_VRFY_PORT
        else vrfyRaw.toIntOrNull()?.takeIf { it in 1..65535 } ?: return Parsed.Bad(Reason.BadPort, vrfyRaw)

        return Parsed.Ok(Link(code, primary, ts, lan, vrfy, ignored, otc, hk))
    }

    /** The whole judgement: the link against what is stored. */
    fun decide(raw: String?, stored: Stored, dialler: Dialler = ANY_DIALLER): Decision = when (val p = parse(raw, dialler)) {
        is Parsed.Bad -> Decision.Refuse(p.reason, p.detail)
        is Parsed.Ok -> decide(p.link, stored)
    }

    fun decide(link: Link, stored: Stored): Decision {
        val storedCode = PairingCrypto.normalize(stored.code)
        val codeChanges = storedCode != link.code
        val lanChanges = stored.lan.toSet() != link.lan.toSet()
        val music = stored.music
        val sameAsMusic = music != null && music.host == link.host &&
            PairingCrypto.normalize(music.code) == link.code && music.lan.toSet() == link.lan.toSet()
        if (!stored.paired) return Decision.ConfirmFirst(link)
        if (link.devicePaired) {
            // The same QR again while its code is still pending changes nothing.
            // Any other v=2 link replaces the pairing (asked in red). It is never
            // offered as the music desk: that link stays PSK-only.
            val codeChangesV2 = stored.hk != link.hk || stored.otc != link.otc
            return if (!codeChangesV2 && !lanChanges && stored.host == link.host) Decision.NoOp(link.host)
            else Decision.ConfirmReplace(stored.host, link, codeChangesV2, lanChanges, canAdd = false)
        }
        return when {
            !codeChanges && !lanChanges && stored.host == link.host -> Decision.NoOp(link.host)
            sameAsMusic -> Decision.NoOp(link.host)
            else -> Decision.ConfirmReplace(stored.host, link, codeChanges, lanChanges, canAdd = stored.host != link.host)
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
     * CGNAT / tailnet (100.64/10) or ULA (fc00::/7) range. Names never count,
     * and neither does any non-canonical spelling (see [canonicalAddress]).
     */
    fun privateAddress(a: String): Boolean = canonicalPrivate(a, ANY_DIALLER) != null

    /** [a]'s canonical spelling when it is a private literal the dialler reads the same way; else null. */
    fun canonicalPrivate(a: String, dialler: Dialler): String? {
        val (canon, b) = canonicalAddress(a) ?: return null
        if (!privateBytes(b)) return null
        if (!dialler.agrees(canon, b)) return null
        return canon
    }

    /** Whether parsed address bytes fall in one of the ranges [privateAddress] names. */
    fun privateBytes(b: ByteArray): Boolean {
        val o = b.map { it.toInt() and 0xFF }
        return when (b.size) {
            4 -> o[0] == 10 || (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168) ||
                (o[0] == 169 && o[1] == 254) || (o[0] == 100 && o[1] in 64..127)
            16 -> (o[0] and 0xFE) == 0xFC || (o[0] == 0xFE && (o[1] and 0xC0) == 0x80)
            else -> false
        }
    }

    /**
     * A strict IP literal: its canonical spelling and its bytes, or null.
     * IPv4 is exactly four decimal octets 0..255 with no leading zero (a
     * libc `inet_aton` reads `010` as octal 8, `0x0a` as hex, `10.1` and
     * `167772161` as other addresses: all refused). IPv6 is hex groups with
     * at most one `::`, no zone id (`%`) and no embedded IPv4; its canonical
     * form is RFC 5952 (lower case, no leading zeros, longest zero run as `::`).
     */
    fun canonicalAddress(a: String): Pair<String, ByteArray>? = ipv4(a) ?: ipv6(a)

    private fun ipv4(a: String): Pair<String, ByteArray>? {
        val parts = a.split('.')
        if (parts.size != 4) return null
        val n = parts.map { p ->
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            if (p.length > 1 && p[0] == '0') return null
            p.toInt().takeIf { it <= 255 } ?: return null
        }
        return n.joinToString(".") to ByteArray(4) { n[it].toByte() }
    }

    private fun ipv6(a: String): Pair<String, ByteArray>? {
        if (':' !in a || '.' in a || '%' in a) return null
        val halves = a.split("::")
        if (halves.size > 2) return null
        val groups = halves.map { h -> if (h.isEmpty()) emptyList() else h.split(':') }
        val all = groups.flatten()
        if (all.any { g -> g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }) return null
        if (halves.size == 1 && all.size != 8) return null
        if (halves.size == 2 && all.size > 7) return null
        val head = groups[0].map { it.toInt(16) }
        val tail = groups.getOrNull(1).orEmpty().map { it.toInt(16) }
        val h = head + List(8 - head.size - tail.size) { 0 } + tail
        val bytes = ByteArray(16) { i -> (if (i % 2 == 0) h[i / 2] shr 8 else h[i / 2] and 0xFF).toByte() }
        // RFC 5952: compress the longest run (≥ 2) of zero groups, the first on a tie.
        var bestAt = -1; var bestLen = 0; var i = 0
        while (i < 8) {
            if (h[i] != 0) { i++; continue }
            var j = i
            while (j < 8 && h[j] == 0) j++
            if (j - i > bestLen) { bestAt = i; bestLen = j - i }
            i = j
        }
        val hex = h.map { Integer.toHexString(it) }
        val canon = if (bestLen < 2) hex.joinToString(":")
        else hex.subList(0, bestAt).joinToString(":") + "::" + hex.subList(bestAt + bestLen, 8).joinToString(":")
        return canon to bytes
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

/**
 * The second check on a LAN address: the platform's own numeric parser (the
 * one a socket connect reaches) must read the canonical literal to the same
 * bytes the pure check range-tested.
 */
val AndroidDialler = PairLinks.Dialler { canonical, bytes ->
    runCatching { android.net.InetAddresses.parseNumericAddress(canonical).address.contentEquals(bytes) }.getOrDefault(false)
}
