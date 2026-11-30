package com.lladlam.melox.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * UI text helpers.
 *
 * The app inlines a lot of copy, so [hotText] takes an explicit stable key and
 * the built-in default; [hotStringResource] does the same for a string resource
 * looked up by its entry name. Both simply return the built-in text: the app no
 * longer carries a remote text-override channel, and the helpers are kept so the
 * call sites stay readable and can be localised in one place.
 */

/** Built-in text; `key` is retained as a stable identifier for call sites. */
@Composable
fun hotText(@Suppress("UNUSED_PARAMETER") key: String, default: String, vararg args: Any): String =
    formatArgs(default, args)

/** Built-in string resource. */
@Composable
fun hotStringResource(@StringRes id: Int, vararg args: Any): String =
    stringResource(id, *args)

private fun formatArgs(text: String, args: Array<out Any>): String {
    if (args.isEmpty()) return text
    return runCatching { String.format(text, *args) }.getOrDefault(text)
}