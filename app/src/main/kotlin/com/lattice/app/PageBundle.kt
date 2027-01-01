package com.lattice.app

import java.util.Base64

/**
 * A mockup as one self-contained page, for a browser that cannot ask the desk
 * for the rest: every file of its folder that it names goes in as a `data:`
 * URI, and a policy that keeps it off the network goes at the top.
 */
object PageBundle {
    private val REF = Regex("""(?<=["'(])(?:\./)?[A-Za-z0-9_\-][A-Za-z0-9_\-./]*\.(?:css|js|mjs|png|jpe?g|svg|webp|gif|woff2?|ttf|otf)(?=["')])""")

    const val POLICY = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'unsafe-inline' 'unsafe-eval' data: blob:; form-action 'none'\">" +
        // Best effort, as in the preview: a policy does not reach WebRTC.
        "<script>for(const n of ['RTCPeerConnection','webkitRTCPeerConnection','RTCDataChannel','WebTransport'])" +
        "Object.defineProperty(window,n,{value:undefined,writable:false,configurable:false})</script>"

    /** Characters a packed page may reach: a name repeated many times repeats its file. */
    const val LIMIT = 32 * 1024 * 1024
    private const val DEPTH = 4
    private const val FILES = 200

    /** The page is more than a phone should be handed. */
    class TooBig : Exception("too big")

    /** [load]: the bytes of a path below the page's folder, or null when it has no such file. */
    suspend fun bundle(html: String, load: suspend (String) -> ByteArray?): String =
        sealed(Packer(load).inline(html, "", emptySet()))

    private class Packer(private val load: suspend (String) -> ByteArray?) {
        private val files = HashMap<String, ByteArray?>()

        /** [dir]: where [text]'s names start; [open]: the stylesheets it is inside. */
        suspend fun inline(text: String, dir: String, open: Set<String>): String {
            val out = StringBuilder()
            var last = 0
            for (m in REF.findAll(text)) {
                val rel = m.value.removePrefix("./")
                if (rel.split('/').any { it.isEmpty() || it.startsWith(".") }) continue
                val data = data(FilePaths.join(dir, rel), open) ?: continue
                if (out.length.toLong() + (m.range.first - last) + data.length > LIMIT) throw TooBig()
                out.append(text, last, m.range.first).append(data)
                last = m.range.last + 1
            }
            if (out.length.toLong() + (text.length - last) > LIMIT) throw TooBig()
            return out.append(text, last, text.length).toString()
        }

        private suspend fun data(path: String, open: Set<String>): String? {
            // A stylesheet that leads back to itself stops here.
            if (path in open) return null
            if (path !in files) {
                if (files.size >= FILES) throw TooBig()
                files[path] = load(path)
            }
            val bytes = files[path] ?: return null
            val body = if (!path.endsWith(".css") || open.size >= DEPTH) bytes else
                // A stylesheet's own pictures and faces are named beside it.
                inline(String(bytes), path.substringBeforeLast('/', ""), open + path).toByteArray()
            if (body.size > LIMIT / 4 * 3) throw TooBig()
            return "data:${FilePaths.mime(path)};base64,${Base64.getEncoder().encodeToString(body)}"
        }
    }

    /**
     * The policy ahead of everything the page says: looking for its `<head>`
     * would let a page name one inside a comment and escape it. A meta before
     * `<html>` is put in the head by the parser.
     */
    private fun sealed(html: String): String =
        "<!doctype html>" + POLICY + html.removePrefix("\uFEFF").replaceFirst(DOCTYPE, "")

    private val DOCTYPE = Regex("^\\s*<!doctype[^>]*>", RegexOption.IGNORE_CASE)
}
