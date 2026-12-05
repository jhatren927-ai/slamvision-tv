package com.slamvision.tv

import android.content.Context
import android.graphics.Typeface

/** Oswald (SIL Open Font License) bundled in assets/fonts. Falls back to system fonts if missing. */
object Fonts {
    @Volatile private var boldTf: Typeface? = null
    @Volatile private var regularTf: Typeface? = null

    fun bold(c: Context): Typeface = boldTf ?: load(c, "fonts/Oswald-Bold.ttf", Typeface.DEFAULT_BOLD).also { boldTf = it }
    fun regular(c: Context): Typeface = regularTf ?: load(c, "fonts/Oswald-Regular.ttf", Typeface.DEFAULT).also { regularTf = it }

    private fun load(c: Context, path: String, fallback: Typeface): Typeface =
        runCatching { Typeface.createFromAsset(c.applicationContext.assets, path) }.getOrDefault(fallback)
}
