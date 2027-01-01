package com.lattice.app

import java.util.Base64

/**
 * A mockup as one self-contained page, for a browser that cannot ask the desk
 * for the rest: every file of its folder that it names goes in as a `data:`
 * URI, and a policy that keeps it off the network goes at the top.
 */
object PageBundle {
    private val REF = Regex("""(?<=["'(])(?:\./)?[A-Za-z0-9_\-][A-Za-z0-9_\-./]*\.(?:css|js|mjs|png|jpe?g|svg|webp|gif|woff2?|ttf|otf)(?=["')])""")

    const val POLICY = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'unsafe-inline' 'unsafe-eval' data: blob:; form-action 'none'\">"

    /** [load]: the bytes of a path below the page's folder, or null when it has no such file. */
    suspend fun bundle(html: String, load: suspend (String) -> ByteArray?): String = sealed(inline(html, load, HashMap()))

    private suspend fun inline(text: String, load: suspend (String) -> ByteArray?, done: HashMap<String, String?>): String {
        val out = StringBuilder()
        var last = 0
        for (m in REF.findAll(text)) {
            val rel = m.value.removePrefix("./")
            if (rel.split('/').any { it.isEmpty() || it.startsWith(".") }) continue
            if (rel !in done) {
                done[rel] = null // a stylesheet that names itself stops here
                done[rel] = load(rel)?.let { bytes ->
                    // A stylesheet's own pictures and faces are named beside it.
                    val dir = rel.substringBeforeLast('/', "")
                    val body = if (!rel.endsWith(".css")) bytes else
                        inline(String(bytes), { load(FilePaths.join(dir, it)) }, HashMap()).toByteArray()
                    "data:${FilePaths.mime(rel)};base64,${Base64.getEncoder().encodeToString(body)}"
                }
            }
            val data = done[rel] ?: continue
            out.append(text, last, m.range.first).append(data)
            last = m.range.last + 1
        }
        return out.append(text, last, text.length).toString()
    }

    /** The policy first in the head; after the doctype where there is no head tag. */
    private fun sealed(html: String): String {
        val at = (Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
            ?: Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE).find(html))?.range?.last?.plus(1) ?: 0
        return html.substring(0, at) + POLICY + html.substring(at)
    }
}
