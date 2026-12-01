package yangfentuozi.preferences

import android.content.SharedPreferences
import kotlin.reflect.KClass

/**
 * 为数据类生成持久化方法，字段名绑定到 [constants] 对象中的同名配置项。
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceData(val constants: KClass<*>)

interface ConfigItem<T> {
    fun coerce(value: T): T = value
    fun readFromSP(sharedPreferences: SharedPreferences): T
    fun writeToSP(editor: SharedPreferences.Editor, value: T)
}

data class LongConfigItem(
    val key: String,
    val def: Long,
    val min: Long,
    val max: Long
) : ConfigItem<Long> {
    override fun coerce(value: Long): Long {
        return value.coerceIn(min, max)
    }

    override fun readFromSP(sharedPreferences: SharedPreferences): Long {
        return coerce(sharedPreferences.getLong(key, def))
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Long) {
        editor.putLong(key, coerce(value))
    }
}

data class IntConfigItem(
    val key: String,
    val def: Int,
    val min: Int,
    val max: Int
) : ConfigItem<Int> {
    override fun coerce(value: Int): Int {
        return value.coerceIn(min, max)
    }

    override fun readFromSP(sharedPreferences: SharedPreferences): Int {
        return coerce(sharedPreferences.getInt(key, def))
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Int) {
        editor.putInt(key, coerce(value))
    }
}

data class FloatConfigItem(
    val key: String,
    val def: Float,
    val min: Float,
    val max: Float
) : ConfigItem<Float> {
    override fun coerce(value: Float): Float {
        return value.coerceIn(min, max)
    }

    override fun readFromSP(sharedPreferences: SharedPreferences): Float {
        return coerce(sharedPreferences.getFloat(key, def))
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Float) {
        editor.putFloat(key, coerce(value))
    }
}

data class BooleanConfigItem(
    val key: String,
    val def: Boolean
) : ConfigItem<Boolean> {
    override fun readFromSP(sharedPreferences: SharedPreferences): Boolean {
        return sharedPreferences.getBoolean(key, def)
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Boolean) {
        editor.putBoolean(key, value)
    }
}

data class StringConfigItem(
    val key: String,
    val def: String,
    val allowBlank: Boolean = true
) : ConfigItem<String> {
    override fun coerce(value: String): String {
        return if (allowBlank) value else value.ifBlank { def }
    }

    override fun readFromSP(sharedPreferences: SharedPreferences): String {
        return sharedPreferences.getString(key, def) ?: def
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: String) {
        editor.putString(key, value)
    }
}

data class StringSetConfigItem(
    val key: String,
    val def: Set<String> = emptySet()
) : ConfigItem<Set<String>> {
    override fun readFromSP(sharedPreferences: SharedPreferences): Set<String> {
        return sharedPreferences.getStringSet(key, def)?.toSet() ?: def
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Set<String>) {
        editor.putStringSet(key, value)
    }
}

data class EnumKeyMapConfigItem<K, V>(
    val key: String,
    val def: Map<K, V>,
    val keyConverter: EnumConfigConverter<K>,
    val valueConverter: EnumConfigConverter<V>
) : ConfigItem<Map<K, V>> where K : Enum<K>, V : Enum<V> {
    override fun readFromSP(sharedPreferences: SharedPreferences): Map<K, V> {
        return sharedPreferences.getStringSet(key, null)?.let(::fromStringSet) ?: def
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: Map<K, V>) {
        editor.putStringSet(key, toStringSet(value))
    }

    private fun fromStringSet(values: Set<String>): Map<K, V> {
        return values.mapNotNull { value ->
            val parts = value.split(ENTRY_SEPARATOR, limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val keyValue = parts[0].toIntOrNull() ?: return@mapNotNull null
            val mappedValue = parts[1].toIntOrNull() ?: return@mapNotNull null
            val enumKey = keyConverter.fromValue(keyValue) ?: return@mapNotNull null
            val enumValue = valueConverter.fromValue(mappedValue) ?: return@mapNotNull null
            enumKey to enumValue
        }.toMap()
    }

    private fun toStringSet(value: Map<K, V>): Set<String> {
        return value.mapTo(LinkedHashSet()) { (enumKey, enumValue) ->
            "${keyConverter.toValue(enumKey)}$ENTRY_SEPARATOR${valueConverter.toValue(enumValue)}"
        }
    }

    private companion object {
        const val ENTRY_SEPARATOR = ":"
    }
}

data class EnumConfigItem<T>(
    val key: String,
    val def: T,
    val converter: EnumConfigConverter<T>
) : ConfigItem<T> where T : Enum<T> {

    override fun readFromSP(sharedPreferences: SharedPreferences): T {
        return converter.fromValue(sharedPreferences.getInt(key, converter.toValue(def))) ?: def
    }

    override fun writeToSP(editor: SharedPreferences.Editor, value: T) {
        editor.putInt(key, converter.toValue(value))
    }
}

interface EnumConfigConverter<T> where T : Enum<T> {
    fun fromValue(value: Int): T?
    fun toValue(value: T): Int
}
