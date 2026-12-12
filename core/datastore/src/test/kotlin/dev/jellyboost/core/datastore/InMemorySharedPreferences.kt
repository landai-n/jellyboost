package dev.jellyboost.core.datastore

import android.content.SharedPreferences

/** Strings only — all [CredentialSlots] stores. Edits land on [SharedPreferences.Editor.apply], as a batch. */
internal class InMemorySharedPreferences : SharedPreferences {
    val values = linkedMapOf<String, Any?>()

    override fun getAll(): Map<String, *> = values.toMap()

    override fun getString(
        key: String,
        defValue: String?,
    ): String? = values[key] as? String ?: defValue

    override fun getStringSet(
        key: String,
        defValues: Set<String>?,
    ): Set<String>? = throw UnsupportedOperationException()

    override fun getInt(
        key: String,
        defValue: Int,
    ): Int = throw UnsupportedOperationException()

    override fun getLong(
        key: String,
        defValue: Long,
    ): Long = throw UnsupportedOperationException()

    override fun getFloat(
        key: String,
        defValue: Float,
    ): Float = throw UnsupportedOperationException()

    override fun getBoolean(
        key: String,
        defValue: Boolean,
    ): Boolean = throw UnsupportedOperationException()

    override fun contains(key: String): Boolean = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = linkedMapOf<String, String?>()
        private val removes = mutableSetOf<String>()
        private var clearFirst = false

        override fun putString(
            key: String,
            value: String?,
        ) = apply { puts[key] = value }

        override fun putStringSet(
            key: String,
            values: Set<String>?,
        ) = throw UnsupportedOperationException()

        override fun putInt(
            key: String,
            value: Int,
        ) = throw UnsupportedOperationException()

        override fun putLong(
            key: String,
            value: Long,
        ) = throw UnsupportedOperationException()

        override fun putFloat(
            key: String,
            value: Float,
        ) = throw UnsupportedOperationException()

        override fun putBoolean(
            key: String,
            value: Boolean,
        ) = throw UnsupportedOperationException()

        override fun remove(key: String) = apply { removes += key }

        override fun clear() = apply { clearFirst = true }

        override fun commit(): Boolean {
            if (clearFirst) values.clear()
            removes.forEach { values.remove(it) }
            puts.forEach { (key, value) -> values[key] = value }
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
