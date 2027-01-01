package mini.pic

import android.content.Context
import android.os.Build
import java.io.DataInputStream
import java.util.Locale

internal object Str {
    @Volatile
    private var table: Pair<Array<String>, Array<String>>? = null

    private fun load(context: Context): Pair<Array<String>, Array<String>> {
        table?.let { return it }
        synchronized(this) {
            table?.let { return it }
            val result = context.assets.open("s.bin").use { raw ->
                val data = DataInputStream(raw)
                val count = data.readUnsignedShort()
                val en = Array(count) {
                    val len = data.readUnsignedShort()
                    if (len == 0) "" else {
                        val bytes = ByteArray(len)
                        data.readFully(bytes)
                        String(bytes, Charsets.UTF_8)
                    }
                }
                val zh = Array(count) { idx ->
                    val len = data.readUnsignedShort()
                    if (len == 0) en[idx] else {
                        val bytes = ByteArray(len)
                        data.readFully(bytes)
                        String(bytes, Charsets.UTF_8)
                    }
                }
                en to zh
            }
            table = result
            return result
        }
    }

    @Suppress("DEPRECATION")
    private fun currentLocale(context: Context): Locale {
        val cfg = context.resources.configuration
        return if (Build.VERSION.SDK_INT >= 24) cfg.locales[0] else cfg.locale
    }

    fun get(context: Context, id: Int): String {
        val (en, zh) = load(context)
        val locale = currentLocale(context)
        val arr = if (locale.language.startsWith("zh", ignoreCase = true)) zh else en
        return arr[id]
    }

    fun format(context: Context, id: Int, vararg args: Any?): String =
        String.format(currentLocale(context), get(context, id), *args)
}

internal fun Context.s(id: Int): String = Str.get(this, id)
internal fun Context.s(id: Int, vararg args: Any?): String = Str.format(this, id, *args)
