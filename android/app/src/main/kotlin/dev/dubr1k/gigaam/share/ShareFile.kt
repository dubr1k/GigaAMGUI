package dev.dubr1k.gigaam.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider

class ShareFileProvider : FileProvider()

fun shareFileIntent(context: Context, file: java.io.File, mimeType: String, displayName: String = file.name): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, displayName)
    return Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
