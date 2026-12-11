package dev.dubr1k.gigaam.text

import android.content.Context
import androidx.annotation.StringRes

/**
 * Ошибка с готовой строкой ресурса.
 *
 * Сообщения об ошибках показываются пользователю как есть, поэтому их нельзя
 * писать строкой в коде: язык интерфейса выбирает система. Сама ошибка хранит
 * только идентификатор строки и аргументы, а текст собирается там, где есть
 * [Context].
 */
class LocalizedError(
    @StringRes val messageRes: Int,
    val args: List<Any> = emptyList(),
    cause: Throwable? = null,
) : Exception(messageRes.toString(), cause)

/** Текст ошибки на языке устройства: своя строка, своё сообщение или запасная строка. */
fun Throwable.translate(context: Context, @StringRes fallback: Int): String =
    when (this) {
        is LocalizedError -> context.getString(messageRes, *args.toTypedArray())
        else -> message?.takeIf { it.isNotBlank() } ?: context.getString(fallback)
    }
