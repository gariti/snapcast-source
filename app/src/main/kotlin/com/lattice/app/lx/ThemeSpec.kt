package com.lattice.app.lx

/**
 * The desk's theme as the phone holds it: the `theme` frame's payload
 * (THEME-PROTOCOL.md, lattice-link `theme.rs`), parsed with no Android in it
 * (unit-tested in `ThemeSpecTest`).
 *
 * Every member is optional on the wire. A member that is missing or malformed
 * falls back to the built-in default for THAT member alone ([DEFAULT], the
 * desk's values on 2026-12-08); unknown members are ignored. Colours are ARGB
 * ints, sizes are multiples of the unit, alphas are 0..1.
 */
data class ThemeSpec(
    val rev: Long = 0,
    val colors: Map<String, Int> = DEFAULT_COLORS,
    val ink2: Float = 0.74f,
    val ink3: Float = 0.56f,
    /** `type.faceText`: the words face. Only Geist is bundled; anything else falls back to it. */
    val faceText: String = "Geist",
    /** `type.face`: the code face. Only Geist Mono is bundled. */
    val faceCode: String = "Geist Mono",
    val roles: Map<String, TypeSpec> = DEFAULT_ROLES,
    val radius: Radius = Radius(),
    val bubble: Bubble = Bubble(),
    val field: Field = Field(),
    val codeBox: CodeBox = CodeBox(),
    val chat: Chat = Chat(),
) {
    data class TypeSpec(
        /** `"text"` (the words face) or `"data"` (the code face). */
        val face: String = "text",
        val size: Float = 1f,
        /** 300 / 400 / 500 / 600. */
        val weight: Int = 400,
        val lineHeight: Float = 1.3f,
        val trackingEm: Float = 0f,
        val caps: Boolean = false,
    )
    data class Radius(val card: Float = 0.4f, val chip: Float = 0.3f, val keycap: Float = 0.28f, val pane: Float = 0.8f, val row: Float = 0.25f)
    data class Bubble(val fill: Float = 0.11f, val radius: Float = 1f, val max: Float = 0.78f, val padX: Float = 0.9f, val padY: Float = 0.55f)
    data class Field(val fill: Float = 0.06f, val fillFocused: Float = 0.09f, val rimIdle: Float = 0.2f, val ruleFocused: Float = 0.8f, val areaRadius: Float = 1.3f)
    data class CodeBox(val fill: Float = 0.05f, val rim: Float = 0.12f, val radius: Float = 0.45f, val padX: Float = 0.7f, val padY: Float = 0.55f)
    data class Chat(val turnGap: Float = 1.25f, val partGap: Float = 0.6f)

    fun color(name: String): Int = colors[name] ?: DEFAULT_COLORS.getValue(name)
    fun role(name: String): TypeSpec = roles[name] ?: DEFAULT_ROLES[name] ?: TypeSpec()

    companion object {
        val COLOR_NAMES = listOf(
            "accent", "onAccent", "ink", "ground", "surface", "line", "muted", "ok", "caution",
            "warn", "confirm", "wallpaper1", "wallpaper2", "wallpaper3",
        )

        val DEFAULT_COLORS: Map<String, Int> = mapOf(
            "accent" to 0xFFFE987F.toInt(), "onAccent" to 0xFF070000.toInt(), "ink" to 0xFFDCD6F5.toInt(),
            "ground" to 0xFF070000.toInt(), "surface" to 0xFF070000.toInt(), "line" to 0xFF8D927E.toInt(),
            "muted" to 0xFFD9DCE7.toInt(), "ok" to 0xFF3BD53B.toInt(), "caution" to 0xFFCAD53B.toInt(),
            "warn" to 0xFFBA0000.toInt(), "confirm" to 0xFFE5484D.toInt(), "wallpaper1" to 0xFFCA6935.toInt(),
            "wallpaper2" to 0xFF3BD53B.toInt(), "wallpaper3" to 0xFFF0494C.toInt(),
        )

        /** The desk's `type.roles` on 2026-12-08 (theme-sample.json). */
        val DEFAULT_ROLES: Map<String, TypeSpec> = mapOf(
            "action" to TypeSpec("text", 0.9f, 500, 1f, 0f),
            "body" to TypeSpec("text", 1f, 400, 1.5f, 0f),
            "caption" to TypeSpec("text", 0.833f, 400, 1.35f, 0f),
            "data" to TypeSpec("data", 1f, 400, 1.3f, 0f),
            "display" to TypeSpec("text", 1.728f, 300, 1.1f, -0.02f),
            "heading" to TypeSpec("text", 1.2f, 600, 1.25f, -0.01f),
            "label" to TypeSpec("text", 0.75f, 600, 1.2f, 0.07f, caps = true),
            "title" to TypeSpec("text", 1.44f, 600, 1.15f, -0.015f),
        )

        val DEFAULT = ThemeSpec()

        /** `#rrggbb` (or `#aarrggbb`) → ARGB, null when it is not one. */
        fun parseColor(v: Any?): Int? {
            val s = (v as? String)?.trim() ?: return null
            if (!s.startsWith("#")) return null
            val hex = s.substring(1)
            if (hex.any { it !in "0123456789abcdefABCDEF" }) return null
            return when (hex.length) {
                6 -> (0xFF000000 or hex.toLong(16)).toInt()
                8 -> hex.toLong(16).toInt()
                else -> null
            }
        }

        private fun num(v: Any?): Float? = when (v) {
            is Long -> v.toFloat(); is Int -> v.toFloat(); is Double -> v.toFloat().takeIf { it.isFinite() }
            is Float -> v.takeIf { it.isFinite() }; else -> null
        }

        @Suppress("UNCHECKED_CAST")
        private fun obj(v: Any?): Map<String, Any?>? = v as? Map<String, Any?>

        /** A number in [lo, hi], else [dflt]. */
        private fun Map<String, Any?>?.f(key: String, dflt: Float, lo: Float = 0f, hi: Float = 100f): Float =
            num(this?.get(key))?.takeIf { it in lo..hi } ?: dflt

        private fun weight(v: Any?): Int? = when (v) {
            "light" -> 300; "regular" -> 400; "medium" -> 500; "semibold" -> 600; "bold" -> 700
            is Long -> v.toInt().takeIf { it in 100..900 }
            else -> null
        }

        private fun parseRole(v: Any?, dflt: TypeSpec): TypeSpec {
            val m = obj(v) ?: return dflt
            return TypeSpec(
                face = (m["face"] as? String)?.takeIf { it == "text" || it == "data" } ?: dflt.face,
                size = m.f("size", dflt.size, 0.3f, 5f),
                weight = weight(m["weight"]) ?: dflt.weight,
                lineHeight = m.f("lineHeight", dflt.lineHeight, 0.8f, 3f),
                trackingEm = m.f("trackingEm", dflt.trackingEm, -0.2f, 0.5f),
                caps = m["caps"] as? Boolean ?: dflt.caps,
            )
        }

        /**
         * Parse a `theme` frame (or the persisted copy of one). Never throws;
         * anything it cannot read keeps its default.
         */
        fun parse(m: Map<String, Any?>): ThemeSpec {
            val d = DEFAULT
            val color = obj(m["color"])
            val colors = COLOR_NAMES.associateWith { n -> parseColor(color?.get(n)) ?: DEFAULT_COLORS.getValue(n) }
            val type = obj(m["type"])
            val wireRoles = obj(type?.get("roles"))
            val roles = HashMap(DEFAULT_ROLES)
            wireRoles?.forEach { (k, v) -> roles[k] = parseRole(v, DEFAULT_ROLES[k] ?: TypeSpec()) }
            val r = obj(m["radius"]); val b = obj(m["bubble"]); val f = obj(m["field"])
            val c = obj(m["codeBox"]); val ch = obj(m["chat"])
            return ThemeSpec(
                rev = (m["rev"] as? Long) ?: 0L,
                colors = colors,
                ink2 = type.f("ink2", d.ink2, 0f, 1f),
                ink3 = type.f("ink3", d.ink3, 0f, 1f),
                faceText = (type?.get("faceText") as? String)?.takeIf { it.isNotBlank() } ?: d.faceText,
                faceCode = (type?.get("face") as? String)?.takeIf { it.isNotBlank() } ?: d.faceCode,
                roles = roles,
                radius = Radius(
                    r.f("card", d.radius.card, 0f, 5f), r.f("chip", d.radius.chip, 0f, 5f),
                    r.f("keycap", d.radius.keycap, 0f, 5f), r.f("pane", d.radius.pane, 0f, 5f), r.f("row", d.radius.row, 0f, 5f),
                ),
                bubble = Bubble(
                    b.f("fill", d.bubble.fill, 0f, 1f), b.f("radius", d.bubble.radius, 0f, 5f),
                    b.f("max", d.bubble.max, 0.3f, 1f), b.f("padX", d.bubble.padX, 0f, 5f), b.f("padY", d.bubble.padY, 0f, 5f),
                ),
                field = Field(
                    f.f("fill", d.field.fill, 0f, 1f), f.f("fillFocused", d.field.fillFocused, 0f, 1f),
                    f.f("rimIdle", d.field.rimIdle, 0f, 1f), f.f("ruleFocused", d.field.ruleFocused, 0f, 1f),
                    f.f("areaRadius", d.field.areaRadius, 0f, 5f),
                ),
                codeBox = CodeBox(
                    c.f("fill", d.codeBox.fill, 0f, 1f), c.f("rim", d.codeBox.rim, 0f, 1f), c.f("radius", d.codeBox.radius, 0f, 5f),
                    c.f("padX", d.codeBox.padX, 0f, 5f), c.f("padY", d.codeBox.padY, 0f, 5f),
                ),
                chat = Chat(ch.f("turnGap", d.chat.turnGap, 0f, 5f), ch.f("partGap", d.chat.partGap, 0f, 5f)),
            )
        }

        /** Faces the app bundles; a theme naming another face falls back to these. */
        fun bundledText(face: String): Boolean = face.equals("Geist", ignoreCase = true)
        fun bundledCode(face: String): Boolean = face.equals("Geist Mono", ignoreCase = true)
    }
}
