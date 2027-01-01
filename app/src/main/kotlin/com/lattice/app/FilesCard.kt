package com.lattice.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxCard
import com.lattice.app.lx.LxEmptyState
import com.lattice.app.lx.LxRow
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

private const val TAG = "Files"
private const val TEXT_LIMIT = 1L * 1024 * 1024
private const val PAGE_LIMIT = 16L * 1024 * 1024

/**
 * The desk's shared folders, read only. Where you are is three saved strings:
 * no root = the folders; a root = a listing; a file = that file. Back goes up
 * one of those and then closes the card.
 */
@Composable
fun FilesCard(onPair: () -> Unit) {
    val can by Link.filesAvailable.collectAsState()
    var root by rememberSaveable { mutableStateOf<String?>(null) }
    var dir by rememberSaveable { mutableStateOf("") }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }

    BackHandler(enabled = file != null || root != null) {
        when {
            file != null -> file = null
            dir.isNotEmpty() -> dir = FilePaths.parent(dir)
            else -> root = null
        }
    }

    val r = root
    val f = file
    val title = f ?: r?.let { if (dir.isEmpty()) it else dir.substringAfterLast('/') } ?: stringResource(R.string.files_title)
    when {
        !can -> LxCard(
            Modifier.fillMaxSize(),
            top = { LxText(stringResource(R.string.files_title), Type.title) },
            bottom = { LxButton(stringResource(R.string.pairing_title), onClick = onPair) },
        ) {
            LxEmptyState(headline = stringResource(R.string.files_need_pair), footnote = stringResource(R.string.files_need_pair_body))
        }
        r != null && f != null -> FileView(r, FilePaths.join(dir, f), f)
        else -> Listing(
            title, r, dir, attempt,
            onRetry = { attempt++ },
            onRoot = { root = it; dir = "" },
            onEntry = { e -> if (e.dir) dir = FilePaths.join(dir, e.name) else file = e.name },
        )
    }
}

@Composable
private fun Listing(
    title: String,
    root: String?,
    dir: String,
    attempt: Int,
    onRetry: () -> Unit,
    onRoot: (String) -> Unit,
    onEntry: (FileLink.Entry) -> Unit,
) {
    var roots by remember { mutableStateOf<List<String>?>(null) }
    var entries by remember(root, dir) { mutableStateOf<List<FileLink.Entry>?>(null) }
    var more by remember(root, dir) { mutableStateOf(false) }
    var error by remember(root, dir) { mutableStateOf<String?>(null) }
    LaunchedEffect(root, dir, attempt) {
        error = null
        try {
            if (root == null) roots = Link.files.roots()
            else Link.files.list(root, dir).let { entries = it.first; more = it.second }
        } catch (e: FileLink.Failed) {
            error = e.message
        }
    }
    LxCard(
        Modifier.fillMaxSize(),
        top = { LxText(title, Type.title, maxLines = 1) },
        bottom = if (error != null) {
            { LxButton(stringResource(R.string.files_retry), onClick = onRetry) }
        } else null,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            val shown = if (root == null) roots else entries
            when {
                error != null -> LxStatus(error!!, StatusTone.Error)
                shown == null -> LxStatus(stringResource(R.string.files_waiting))
                shown.isEmpty() -> LxStatus(stringResource(R.string.files_empty))
                root == null -> for (name in roots.orEmpty()) LxRow(name, icon = Icons.Outlined.Folder, chevron = true) { onRoot(name) }
                else -> for (e in entries.orEmpty()) LxRow(
                    e.name,
                    meta = if (e.dir) null else FilePaths.size(e.size),
                    icon = if (e.dir) Icons.Outlined.Folder else Icons.Outlined.Description,
                    chevron = e.dir,
                ) { onEntry(e) }
            }
            if (more) LxStatus(stringResource(R.string.files_more), StatusTone.Warn)
        }
    }
}

/** A private copy for viewing and sharing. One folder per file so the name survives. */
private suspend fun fetch(ctx: Context, root: String, path: String, name: String): File {
    val dir = File(ctx.cacheDir, "files/" + Integer.toHexString("$root/$path".hashCode()))
    return withContext(Dispatchers.IO) {
        dir.mkdirs()
        val part = File(dir, "part")
        try {
            part.outputStream().use { Link.files.read(root, path, it) }
        } catch (e: Exception) {
            part.delete()
            throw e
        }
        File(dir, name).also { it.delete(); part.renameTo(it) }
    }
}

@Composable
private fun FileView(root: String, path: String, name: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = FilePaths.kind(name)
    var local by remember(root, path) { mutableStateOf<File?>(null) }
    var status by remember(root, path) { mutableStateOf<Pair<String, StatusTone>?>(null) }
    val waiting = stringResource(R.string.files_waiting)
    val saved = stringResource(R.string.files_saved)
    val failed = stringResource(R.string.files_failed)
    val noApp = stringResource(R.string.files_no_app)

    // A page is fetched by its view, piece by piece as it asks; the rest up front.
    LaunchedEffect(root, path) {
        if (kind == FilePaths.Kind.Page || kind == FilePaths.Kind.Other) return@LaunchedEffect
        try {
            local = fetch(ctx, root, path, name)
        } catch (e: FileLink.Failed) {
            status = (e.message ?: failed) to StatusTone.Error
        }
    }
    fun withFile(then: (File) -> Unit) = scope.launch {
        try {
            val f = local ?: run { status = waiting to StatusTone.Info; fetch(ctx, root, path, name) }
            local = f
            status = null
            then(f)
        } catch (e: FileLink.Failed) {
            status = (e.message ?: failed) to StatusTone.Error
        }
    }

    LxCard(
        Modifier.fillMaxSize(),
        top = { LxText(name, Type.title, maxLines = 1) },
        between = status?.let { s -> { LxStatus(s.first, s.second) } },
        bottom = {
            LxButton(stringResource(R.string.files_open_with)) { withFile { if (!FileOut.open(ctx, it)) status = noApp to StatusTone.Warn } }
            LxButton(stringResource(R.string.files_share)) { withFile { if (!FileOut.share(ctx, it)) status = noApp to StatusTone.Warn } }
            LxButton(stringResource(R.string.files_download)) {
                withFile { f ->
                    scope.launch { status = if (FileOut.download(ctx, f)) saved to StatusTone.Ok else failed to StatusTone.Error }
                }
            }
        },
    ) {
        val f = local
        when {
            kind == FilePaths.Kind.Page -> PageView(root, path, Modifier.fillMaxSize())
            kind == FilePaths.Kind.Other -> LxStatus(stringResource(R.string.files_no_preview))
            f == null -> if (status == null) LxStatus(waiting)
            kind == FilePaths.Kind.Picture -> PictureFile(f, name)
            else -> TextFile(f, kind == FilePaths.Kind.Markdown)
        }
    }
}

@Composable
private fun TextFile(file: File, markdown: Boolean) {
    val text = remember(file) { if (file.length() > TEXT_LIMIT) null else runCatching { file.readText() }.getOrNull() }
    if (text == null) {
        LxStatus(stringResource(R.string.files_no_preview))
        return
    }
    SelectionContainer {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            if (markdown) MarkdownText(text) else LxText(text, Type.caption)
        }
    }
}

@Composable
private fun PictureFile(file: File, name: String) {
    val bitmap = remember(file) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    if (bitmap == null) {
        LxStatus(stringResource(R.string.files_no_preview))
        return
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Image(
        bitmap.asImageBitmap(), contentDescription = name,
        modifier = Modifier.fillMaxSize().clipToBounds()
            .pointerInput(file) {
                detectTransformGestures { _, drag, by, _ ->
                    zoom = (zoom * by).coerceIn(1f, 8f)
                    pan = if (zoom == 1f) Offset.Zero else pan + drag
                }
            }
            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
    )
}

/**
 * A mockup, live. Its scripts run, so it gets nothing else: every request is
 * answered here (from this folder over the link, or refused), the network is
 * blocked underneath that, a CSP closes sockets, and there is no bridge into
 * the app.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PageView(root: String, path: String, modifier: Modifier) {
    val ctx = LocalContext.current
    val url = remember(root, path) {
        android.net.Uri.Builder().scheme("https").authority(FilePaths.HOST).appendPath(root)
            .apply { path.split('/').forEach { appendPath(it) } }.build().toString()
    }
    val web = remember(url) {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val u = request.url
                    val rel = FilePaths.requested(root, u.scheme, u.host, u.pathSegments) ?: return refusal()
                    // Called off the UI thread, so it may wait for the link.
                    return try {
                        val out = ByteArrayOutputStream()
                        runBlocking { Link.files.read(root, rel, out, PAGE_LIMIT) }
                        val mime = FilePaths.mime(rel)
                        WebResourceResponse(mime, if (mime.startsWith("text/")) "utf-8" else null, 200, "OK", HEADERS, ByteArrayInputStream(out.toByteArray()))
                    } catch (e: FileLink.Failed) {
                        Log.w(TAG, "page: ${e.code}")
                        refusal()
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.host != FilePaths.HOST
            }
            loadUrl(url)
        }
    }
    DisposableEffect(web) {
        onDispose {
            web.destroy()
            WebStorage.getInstance().deleteOrigin("https://${FilePaths.HOST}")
        }
    }
    AndroidView({ web }, modifier)
}

private val HEADERS = mapOf(
    "Content-Security-Policy" to
        "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:; connect-src 'self' data: blob:; form-action 'none'",
    "Cache-Control" to "no-store",
)

private fun refusal() = WebResourceResponse("text/plain", "utf-8", 404, "Not shared", HEADERS, ByteArrayInputStream(ByteArray(0)))

/** What leaves the app with a file: only on a tap. */
private object FileOut {
    private fun uri(ctx: Context, f: File) = FileProvider.getUriForFile(ctx, ctx.packageName + ".pictures", f)

    private fun start(ctx: Context, intent: Intent, uri: android.net.Uri): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(null, uri)
        ctx.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.onFailure { Log.w(TAG, "hand out: $it") }.isSuccess

    fun open(ctx: Context, f: File): Boolean {
        val u = uri(ctx, f)
        return start(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(u, FilePaths.mime(f.name)), u)
    }

    fun share(ctx: Context, f: File): Boolean {
        val u = uri(ctx, f)
        return start(ctx, Intent(Intent.ACTION_SEND).setType(FilePaths.mime(f.name)).putExtra(Intent.EXTRA_STREAM, u), u)
    }

    /** Into `Download/Lattice`. */
    suspend fun download(ctx: Context, f: File): Boolean = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        var uri: android.net.Uri? = null
        try {
            uri = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(MediaStore.Downloads.MIME_TYPE, FilePaths.mime(f.name))
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Lattice")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }) ?: error("no row")
            cr.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "download: $e")
            uri?.let { runCatching { cr.delete(it, null, null) } }
            false
        }
    }
}
