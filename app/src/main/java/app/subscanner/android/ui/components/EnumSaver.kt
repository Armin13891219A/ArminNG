package app.subscanner.android.ui.components

import androidx.compose.runtime.saveable.Saver

/**
 * Restores an enum entry by [name], falling back to [default] for unknown
 * names (e.g. a tab that existed in an older app version).
 */
fun <T : Enum<T>> restoreEnumOrDefault(entries: Array<T>, name: String?, default: T): T =
    entries.firstOrNull { it.name == name } ?: default

/**
 * Saver that persists an enum as its plain name string.
 *
 * The default rememberSaveable saver stores enums as Serializable objects,
 * which embed the (R8-obfuscated) class name in the saved-instance-state
 * bundle. R8 may rename the class in the next release, and Android keeps
 * the task bundle across an in-app update — unparcelling then crashes the
 * app on launch. A name string is stable across releases and obfuscation.
 */
inline fun <reified T : Enum<T>> enumSaver(default: T): Saver<T, String> = Saver(
    save = { it.name },
    restore = { name -> restoreEnumOrDefault(enumValues<T>(), name, default) },
)
