package com.lattice.app

/** Names and addresses for the Files card: pure, so they are tested. */
object FilePaths {
    fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    fun parent(path: String) = path.substringBeforeLast('/', "")

    /**
     * The path below the root that a page request names, or null when it is not
     * ours to serve. [segments] are the URL's decoded path segments: the first is
     * the root. A page gets ITS OWN FOLDER and below (a page at the top of a
     * root gets only itself): what a script could somehow send away is only
     * what came with it.
     */
    fun requested(page: String, root: String, host: String, scheme: String?, asked: String?, segments: List<String>): String? {
        if (scheme != "https" || asked != host || segments.firstOrNull() != root) return null
        val rest = segments.drop(1).filter { it.isNotEmpty() }
        if (rest.isEmpty() || rest.any { it == "." || it == ".." || '/' in it }) return null
        val path = rest.joinToString("/")
        val folder = parent(page)
        return path.takeIf { if (folder.isEmpty()) it == page else it.startsWith("$folder/") }
    }

    private val MOCKUP = Regex("file:///home/[^/]+/Mockups/([^%?#\\\\]+\\.html)")

    /**
     * The path below the "Mockups" folder that a chat's `file://` link names, or
     * null when it is not a mockup page. The desk checks the path again; this
     * only decides what is drawn as a link.
     */
    fun mockup(url: String): String? = MOCKUP.matchEntire(url)?.groupValues?.get(1)
        ?.takeIf { rel -> rel.split('/').none { it.isEmpty() || it.startsWith(".") } }

    private val MIME = mapOf(
        "html" to "text/html", "htm" to "text/html", "css" to "text/css", "js" to "text/javascript",
        "mjs" to "text/javascript", "jsx" to "text/javascript", "json" to "application/json",
        "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
        "webp" to "image/webp", "gif" to "image/gif", "woff" to "font/woff", "woff2" to "font/woff2",
        "ttf" to "font/ttf", "otf" to "font/otf", "pdf" to "application/pdf", "md" to "text/markdown",
        "txt" to "text/plain", "mp4" to "video/mp4", "webm" to "video/webm", "mp3" to "audio/mpeg",
        "wav" to "audio/wav", "ogg" to "audio/ogg", "zip" to "application/zip",
    )

    fun mime(name: String) = MIME[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"

    enum class Kind { Page, Markdown, Text, Picture, Other }

    fun kind(name: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext == "html" || ext == "htm" -> Kind.Page
            ext == "md" -> Kind.Markdown
            ext in setOf("txt", "json", "css", "js", "jsx", "nix", "rs", "kt", "py", "sh", "toml", "kdl", "yml", "yaml", "csv", "log") -> Kind.Text
            ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> Kind.Picture
            else -> Kind.Other
        }
    }

    fun size(bytes: Long) = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1048576.0)
    }
}
