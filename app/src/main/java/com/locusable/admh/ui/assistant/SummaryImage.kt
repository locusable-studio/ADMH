package com.locusable.admh.ui.assistant

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.loadJournalImage
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.ui.components.AppShapes
import com.mikepenz.markdown.model.ReferenceLinkHandler
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import java.net.URI
import kotlinx.coroutines.CancellationException
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType

internal data class SummaryImage(val uri: URI, val caption: String)

private fun ASTNode.imageLink() = children.firstOrNull { it.type == MarkdownElementTypes.INLINE_LINK ||
    it.type == MarkdownElementTypes.FULL_REFERENCE_LINK || it.type == MarkdownElementTypes.SHORT_REFERENCE_LINK }

internal fun ASTNode.imageCaption(source: String): String {
    val link = imageLink() ?: return ""
    val label = link.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: link.findChildOfType(MarkdownElementTypes.LINK_LABEL)
    return label?.getUnescapedTextInNode(source)?.removeSurrounding("[", "]").orEmpty()
}

internal fun ASTNode.summaryImage(source: String, references: ReferenceLinkHandler?): SummaryImage? {
    val link = imageLink() ?: return null
    val url = link.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getUnescapedTextInNode(source)
        ?: link.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.let { references?.find(it.getUnescapedTextInNode(source)) }
        ?: return null
    val uri = runCatching { URI(url.removeSurrounding("<", ">")) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", true) || uri.host.isNullOrEmpty() || uri.userInfo != null) return null
    return SummaryImage(uri, imageCaption(source))
}

internal fun AnnotatedString.Builder.appendSummaryImage(
    node: ASTNode, source: String, references: ReferenceLinkHandler?, links: TextLinkStyles, open: (SummaryImage) -> Unit,
) {
    val image = node.summaryImage(source, references)
    val caption = node.imageCaption(source).ifBlank { appText(R.string.j_image) }
    if (image == null) append(caption)
    else withLink(LinkAnnotation.Clickable(image.uri.toString(), links) { open(image) }) {
        append(appText(R.string.j_image_link, caption, image.uri.host))
    }
}

@Composable
internal fun SummaryImagePreview(image: SummaryImage, close: () -> Unit) {
    val caption = image.caption.ifBlank { appText(R.string.j_image) }
    AppDialog(title = caption, onDismissRequest = close, text = {
        val result by produceState<Result<android.graphics.Bitmap>?>(null, image.uri) {
            value = try {
                Result.success(loadJournalImage(image.uri))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
            val bitmap = result?.getOrNull()
            when {
                result == null -> CircularProgressIndicator()
                bitmap != null -> Image(bitmap.asImageBitmap(), caption, Modifier.fillMaxWidth().clip(AppShapes.control))
                else -> Text(appText(R.string.j_image_failed), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }, confirmButton = { TextButton(close) { Text(appText(R.string.close_capsules)) } })
}
