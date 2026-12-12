package com.subtitleedit.util

import android.content.SharedPreferences

/** A named group of user settings, including effective defaults that are not persisted yet. */
internal interface SettingsSnapshotStore {
    fun exportSettingsSnapshot(): Map<String, Any>
    fun restoreSettingsSnapshot(values: Map<String, Any>): Int
    fun resetToDefaults()
}

/** Use the same key and type declarations for export and import, including dynamic keys.
 * Reading the destination is unnecessary when validating a backup. */
internal class SettingsSnapshotFields {
    private val readers = linkedMapOf<String, () -> Any?>()
    private val validators = mutableMapOf<String, (Any) -> Boolean>()

    inline fun <reified T : Any> field(
        key: String,
        noinline read: () -> T?,
        crossinline valid: (T) -> Boolean = { true }
    ) {
        readers[key] = read
        validators[key] = { it is T && (it !is Float || it.isFinite()) && valid(it) }
    }

    val keys: Set<String> get() = readers.keys

    fun export(): Map<String, Any> = buildMap {
        readers.forEach { (key, read) -> read()?.let { put(key, it) } }
    }

    fun accepts(key: String, value: Any?): Boolean {
        val validate = validators[key] ?: return false
        return value == null || validate(value)
    }
}

/** Merge only known keys of the expected type; missing keys leave current settings untouched. */
internal fun SharedPreferences.restoreSettingsSnapshot(
    values: Map<String, Any>,
    current: Map<String, Any>,
    remove: Set<String> = emptySet(),
    valid: (String, Any) -> Boolean = { _, _ -> true }
): Int {
    val editor = edit()
    remove.forEach(editor::remove)
    var skipped = 0
    values.forEach { (key, value) ->
        val expected = current[key]
        when {
            !valid(key, value) -> skipped++
            expected is Boolean && value is Boolean -> editor.putBoolean(key, value)
            expected is String && value is String -> editor.putString(key, value)
            expected is Int && value is Int -> editor.putInt(key, value)
            expected is Float && value is Float && value.isFinite() -> editor.putFloat(key, value)
            else -> skipped++
        }
    }
    editor.apply()
    return skipped
}
