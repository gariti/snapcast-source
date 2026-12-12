package com.lattice.app.lx

import android.content.Context
import android.provider.Settings
import android.util.Base64
import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.lattice.app.CborLite
import com.lattice.app.R

/**
 * The phone's share of the desktop's design system, LIVE: colour roles, the
 * ink ladder, ONE unit every size is a ratio of, the type roles and two
 * durations. The values come from the desk's theme (the `theme` frame,
 * THEME-PROTOCOL.md) through [ThemeStore]; until one arrives, the last one
 * received; on a fresh install, the built-in defaults (the desk on 2026-12-08:
 * coral on near-black, Geist).
 */
@Immutable
data class Roles(
    val ground: Color,
    val surface: Color,
    val ink: Color,
    val accent: Color,
    val onAccent: Color,
    val line: Color,
    val warn: Color,
    val muted: Color,
    val ok: Color,
    val caution: Color,
    /** The red of a destructive confirm (one red per screen). */
    val confirm: Color,
    val wallpaper1: Color,
    val wallpaper2: Color,
    val wallpaper3: Color,
) {
    companion object {
        fun of(t: ThemeSpec): Roles {
            fun c(n: String) = Color(t.color(n))
            return Roles(
                ground = c("ground"), surface = c("surface"), ink = c("ink"), accent = c("accent"),
                onAccent = c("onAccent"), line = c("line"), warn = c("warn"), muted = c("muted"), ok = c("ok"),
                caution = c("caution"), confirm = c("confirm"),
                wallpaper1 = c("wallpaper1"), wallpaper2 = c("wallpaper2"), wallpaper3 = c("wallpaper3"),
            )
        }

        /** The built-in defaults (THEME-PROTOCOL.md § Built-in defaults). */
        val lattice: Roles = of(ThemeSpec.DEFAULT)
    }
}

/** The alpha ladder. Ink 2 / ink 3 come from the desk; the rest are the kit's own rungs. */
object Alpha {
    val ink2: Float get() = ThemeStore.spec.ink2
    val ink3: Float get() = ThemeStore.spec.ink3
    const val hairline = 0.08f
    const val chipRest = 0.2f
    const val chipHot = 0.28f
    const val chipCurrent = 0.42f
    const val dim = 0.28f
    const val idleBorder = 0.35f
    val caption: Float get() = ink3
    val secondary: Float get() = ink2
    const val activeBorder = 0.6f
    const val paneIdle = 0.78f
    const val paneActive = 0.92f
    const val keycapFill = 0.14f
    const val keycapBorder = 0.35f
    const val keycapLegend = 0.92f
    const val keycapCaption = 0.68f
    const val sectionIdle = 0.8f
    const val badge = 0.56f
    const val ruleIdle = 0.15f
    const val ruleActive = 0.7f
    const val pending = 0.55f
    const val statusInfo = 0.64f
    const val statusWarn = 0.85f
    const val placeholder = 0.56f
    const val fieldRuleIdle = 0.25f
    const val fieldBoxIdle = 0.03f
    const val fieldBoxFocused = 0.06f
}

/**
 * A type role: size in units, weight, tracking. [mono] = the code face;
 * [lineHeight] a multiple of the size; [caps] = drawn in capitals.
 */
@Immutable
data class TypeRole(
    val size: Float,
    val weight: FontWeight,
    val tracking: TextUnit,
    val mono: Boolean = false,
    val lineHeight: Float = 1.3f,
    val caps: Boolean = false,
)

/** The desk's type roles, read live from [ThemeStore]. */
object Type {
    private fun role(name: String): TypeRole {
        val r = ThemeStore.spec.role(name)
        return TypeRole(
            size = r.size,
            weight = FontWeight(r.weight.coerceIn(100, 900)),
            tracking = r.trackingEm.em,
            mono = r.face == "data",
            lineHeight = r.lineHeight,
            caps = r.caps,
        )
    }
    val body: TypeRole get() = role("body")
    val caption: TypeRole get() = role("caption")
    val display: TypeRole get() = role("display")
    val heading: TypeRole get() = role("heading")
    val label: TypeRole get() = role("label")
    val title: TypeRole get() = role("title")
    val action: TypeRole get() = role("action")
    val data: TypeRole get() = role("data")
}

/**
 * Everything the components size themselves by. [unit] is THE phone unit:
 * 15 dp. The user's font scale multiplies text (sp), never the ratios.
 */
@Immutable
data class Lx(
    val roles: Roles = Roles.lattice,
    val spec: ThemeSpec = ThemeSpec.DEFAULT,
    val unit: Dp = 15.dp,
    val face: FontFamily = FontFamily.SansSerif,
    val mono: FontFamily = FontFamily.Monospace,
    /** The system's animator scale is 0: no roll, no slide, crossfades only, and those instant. */
    val reduceMotion: Boolean = false,
) {
    val fast: Int get() = if (reduceMotion) 0 else 160
    val instant: Int get() = if (reduceMotion) 0 else 80

    fun u(n: Float): Dp = unit * n
    fun sp(role: TypeRole): TextUnit = (unit.value * role.size).sp

    // radii
    val radiusPane: Dp get() = unit * spec.radius.pane
    val radiusCard: Dp get() = unit * spec.radius.card
    val radiusChip: Dp get() = unit * spec.radius.chip
    val radiusRow: Dp get() = unit * spec.radius.row
    val radiusKeycap: Dp get() = unit * spec.radius.keycap
    /** The rounded box of a button (the desk's `button.*.radius`). */
    val radiusButton: Dp get() = unit * 0.45f

    // spacing
    val inset: Dp get() = unit * 0.9f
    val rowPad: Dp get() = unit * 0.5f
    val rowHeight: Dp get() = unit * 3.3f
    val barHeight: Dp get() = unit * 3.1f
    val chipHeight: Dp get() = unit * 2.4f
    val gap: Dp get() = unit * 0.5f
    val gapSmall: Dp get() = unit * 0.3f

    val hairline: Dp get() = 1.dp
    val screenGap: Dp get() = 12.dp
    val screenGapSmall: Dp get() = 8.dp

    fun ink(alpha: Float) = roles.ink.copy(alpha = alpha)
    fun accent(alpha: Float) = roles.accent.copy(alpha = alpha)
    val ink2: Color get() = ink(spec.ink2)
    val ink3: Color get() = ink(spec.ink3)

    /** 48 dp: every tappable target is at least this. */
    val tap: Dp get() = 48.dp
    /** warn as TEXT: mixed toward the ink so it reads on the ground (≥ 4.5:1). */
    val warnText: Color get() = lerp(roles.warn, roles.ink, 0.38f)
    val okText: Color get() = lerp(roles.ok, roles.ink, 0.5f)
    val cautionText: Color get() = lerp(roles.caution, roles.ink, 0.15f)
    /** The armed fill of a destructive button: the confirm red. */
    val warnFill: Color get() = roles.confirm
}

val LocalLx = staticCompositionLocalOf { Lx() }

object LxTheme {
    val current: Lx @Composable get() = LocalLx.current
}

/** Geist and Geist Mono (OFL, vercel/geist-font v1.9.2), the desk's faces, as static weights. */
private val Geist = FontFamily(
    Font(R.font.geist_light, FontWeight.Light),
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
)
private val GeistMono = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
    Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
)

/**
 * The live theme: the last `theme` frame the desk sent, persisted so the next
 * start draws with it before the link is up. Fed by Link on every `theme`
 * frame; read by every composable through [LxTheme] (a Compose state, so a
 * change recomposes what reads it).
 */
object ThemeStore {
    private const val TAG = "ThemeStore"
    private const val KEY = "theme_cbor"
    private val state = mutableStateOf(ThemeSpec.DEFAULT)
    @Volatile private var loaded = false
    private var appCtx: Context? = null

    val spec: ThemeSpec get() = state.value

    /** Called after a new theme is drawn: the home-screen widget redraws in it (todo widget). */
    @Volatile var onChange: ((Context) -> Unit)? = null

    /** Load the persisted theme once per process; later calls only remember the context. */
    fun init(context: Context) {
        val app = context.applicationContext
        appCtx = app
        if (loaded) return
        loaded = true
        val b64 = com.lattice.app.Prefs.of(app).getString(KEY, null) ?: return
        runCatching { ThemeSpec.parse(CborLite.decodeMap(Base64.decode(b64, Base64.NO_WRAP))) }
            .onSuccess { state.value = it }
            .onFailure { Log.w(TAG, "persisted theme unreadable: ${it.message}") }
    }

    /** A `theme` frame from the desk: parse (per-member fallback), draw, persist. */
    fun onFrame(m: Map<String, Any?>) {
        val t = runCatching { ThemeSpec.parse(m) }.getOrNull() ?: return
        if (t == state.value) return
        state.value = t
        val ctx = appCtx ?: return
        runCatching {
            val bytes = CborLite.encode(m - "t")
            com.lattice.app.Prefs.of(ctx).edit().putString(KEY, Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
        }.onFailure { Log.w(TAG, "could not persist the theme: ${it.message}") }
        onChange?.invoke(ctx)
    }
}

/** True when the system's animator duration scale is 0 (Settings › Accessibility › Remove animations). */
fun reduceMotion(context: Context): Boolean =
    runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

/**
 * Provide the live roles, faces and unit, with a theme change animated colour
 * by colour (instant under reduce-motion), and a Material scheme mapped onto
 * the same roles for the few Material pieces still in the tree.
 */
@Composable
fun LxTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val spec = ThemeStore.spec
    val reduce = remember { reduceMotion(ctx) }
    val target = Roles.of(spec)
    @Composable fun anim(c: Color, label: String): Color {
        val v by animateColorAsState(c, if (reduce) snap() else tween(400), label = label)
        return v
    }
    val roles = Roles(
        ground = anim(target.ground, "ground"), surface = anim(target.surface, "surface"), ink = anim(target.ink, "ink"),
        accent = anim(target.accent, "accent"), onAccent = anim(target.onAccent, "onAccent"), line = anim(target.line, "line"),
        warn = anim(target.warn, "warn"), muted = anim(target.muted, "muted"), ok = anim(target.ok, "ok"),
        caution = anim(target.caution, "caution"), confirm = anim(target.confirm, "confirm"),
        wallpaper1 = anim(target.wallpaper1, "w1"), wallpaper2 = anim(target.wallpaper2, "w2"), wallpaper3 = anim(target.wallpaper3, "w3"),
    )
    // Only Geist is bundled: any other face the desk names falls back to it.
    val lx = Lx(roles = roles, spec = spec, face = Geist, mono = GeistMono, reduceMotion = reduce)
    val scheme = darkColorScheme(
        primary = roles.accent, onPrimary = roles.onAccent,
        primaryContainer = roles.accent.copy(alpha = Alpha.chipCurrent), onPrimaryContainer = roles.ink,
        secondary = roles.muted, onSecondary = roles.ground,
        background = roles.ground, onBackground = roles.ink,
        surface = roles.ground, onSurface = roles.ink,
        surfaceVariant = roles.surface, onSurfaceVariant = roles.ink,
        surfaceContainer = roles.surface, surfaceContainerHigh = roles.surface, surfaceContainerHighest = roles.surface,
        outline = roles.ink.copy(alpha = 0.6f), outlineVariant = roles.line.copy(alpha = Alpha.idleBorder),
        error = roles.warn, onError = roles.ground,
        errorContainer = roles.warn.copy(alpha = Alpha.chipCurrent), onErrorContainer = roles.ink,
        scrim = roles.ground,
    )
    CompositionLocalProvider(LocalLx provides lx) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
