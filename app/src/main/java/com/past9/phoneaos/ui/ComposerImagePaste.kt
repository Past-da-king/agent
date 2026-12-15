package com.past9.phoneaos.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R

private const val IMAGE_MIME = "image/*"

/** Consume only image URIs. The field still handles any text left in the clip. */
internal fun ClipData.Item.imageUri(clip: ClipData, resolveType: (Uri) -> String?): Uri? {
    val source = uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT } ?: return null
    if (text != null || htmlText != null || intent != null) return null
    val mime = resolveType(source)
    return source.takeIf {
        mime?.startsWith("image/", ignoreCase = true) ?: clip.description.hasMimeType(IMAGE_MIME)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.composerImagePaste(onPaste: ((List<Uri>, Bundle?) -> Unit)?): Modifier {
    if (onPaste == null) return this
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val label = stringResource(R.string.chat_paste_image)
    val resolveType: (Uri) -> String? = { uri ->
        runCatching { context.contentResolver.getType(uri) }.getOrNull()
    }

    return contentReceiver(ReceiveContentListener { content ->
        val clip = content.clipEntry.clipData
        val images = mutableListOf<Uri>()
        val remaining = content.consume { item ->
            val uri = item.imageUri(clip, resolveType) ?: return@consume false
            images.add(uri)
        }
        if (images.isNotEmpty()) onPaste(images, content.platformTransferableContent?.extras)
        remaining
    }).appendTextContextMenuComponents {
        if (clipboard.primaryClipDescription?.hasMimeType(IMAGE_MIME) == true) {
            item(key = "composer-paste-image", label = label) {
                val clip = clipboard.primaryClip
                if (clip != null) {
                    val images = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).imageUri(clip, resolveType) }
                    if (images.isNotEmpty()) onPaste(images, null)
                }
                close()
            }
        }
    }
}
