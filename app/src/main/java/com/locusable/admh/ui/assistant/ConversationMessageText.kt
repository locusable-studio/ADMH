package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdownFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.locusable.admh.ui.components.LocalHighlightVocabulary
import com.locusable.admh.ui.components.addVocabularyHighlights
import com.locusable.admh.ui.components.highlightDarkTheme
import com.locusable.admh.ui.components.searchHighlight
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import org.intellij.markdown.MarkdownTokenTypes
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.elements.MarkdownCodeBackground
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.elements.MarkdownCheckBox
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.rememberMarkdownState
import org.intellij.markdown.MarkdownElementTypes

private val headings = setOf(
    MarkdownElementTypes.ATX_1, MarkdownElementTypes.ATX_2, MarkdownElementTypes.ATX_3,
    MarkdownElementTypes.ATX_4, MarkdownElementTypes.ATX_5, MarkdownElementTypes.ATX_6,
    MarkdownElementTypes.SETEXT_1, MarkdownElementTypes.SETEXT_2,
)

internal class PreparedMarkdown private constructor(val content: String, val state: State) {
    companion object {
        suspend fun prepare(content: String, previous: PreparedMarkdown? = null): PreparedMarkdown {
            if (previous?.content == content) return previous
            return withContext(Dispatchers.Default) {
                PreparedMarkdown(content, parseMarkdownFlow(content).first { it !is State.Loading })
            }
        }
    }
}

@Composable
internal fun ConversationMessageText(
    content: String,
    fromUser: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    highlightVocabulary: Boolean = false,
    streaming: Boolean = false,
    prepared: PreparedMarkdown? = null,
    journalSummary: Boolean = false,
) {
    val typography = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val links = if (journalSummary) TextLinkStyles(SpanStyle(color = colors.primary,
        fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline))
    else TextLinkStyles(typography.bodyLarge.copy(fontWeight = FontWeight.Bold,
        textDecoration = TextDecoration.Underline).toSpanStyle())
    val minorHeading = if (journalSummary) style.copy(fontWeight = FontWeight.SemiBold) else typography.titleSmall
    val terms = if (highlightVocabulary) LocalHighlightVocabulary.current else emptyMap()
    val darkTheme = highlightDarkTheme()
    val image = if (journalSummary) remember(content) { mutableStateOf<SummaryImage?>(null) } else null
    image?.value?.let { SummaryImagePreview(it) { image.value = null } }
    val references = if (journalSummary) prepared?.state?.referenceLinkHandler else null
    val annotator = remember(terms, darkTheme, image, references, links) {
        if (terms.isEmpty() && image == null) markdownAnnotator() else markdownAnnotator { source, node ->
            when {
                image != null && node.type == MarkdownElementTypes.IMAGE -> {
                    appendSummaryImage(node, source, references, links) { image.value = it }
                    true
                }
                terms.isNotEmpty() && node.type == MarkdownTokenTypes.TEXT -> {
                    val text = node.getUnescapedTextInNode(source)
                    val offset = length
                    append(text)
                    addVocabularyHighlights(text, terms, darkTheme, offset)
                    true
                }
                else -> false
            }
        }
    }
    SelectionContainer(modifier) {
        if (fromUser) Text(if (highlightVocabulary) searchHighlight(content) else androidx.compose.ui.text.AnnotatedString(content), style = style)
        else Markdown(
            state = prepared?.takeIf { it.content == content }?.state
                ?: rememberMarkdownState(content = content, retainState = streaming).state.collectAsState().value,
            annotator = annotator,
            modifier = Modifier.fillMaxWidth(),
            colors = if (journalSummary) markdownColor(
                text = colors.onSurface, dividerColor = colors.outlineVariant.copy(alpha = .6f),
                codeBackground = colors.surfaceContainerLow, inlineCodeBackground = colors.surfaceContainerHigh,
                tableBackground = colors.surfaceContainerLow,
            ) else markdownColor(text = colors.onSurface, dividerColor = Color.Transparent),
            dimens = if (journalSummary) markdownDimens(
                codeBackgroundCornerSize = 14.dp, tableCornerSize = 14.dp, tableCellPadding = 10.dp,
                tableCellWidth = 136.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f),
            ) else markdownDimens(),
            typography = markdownTypography(
                h1 = if (journalSummary) typography.headlineSmall else typography.titleLarge,
                h2 = if (journalSummary) typography.titleLarge else typography.titleMedium,
                h3 = if (journalSummary) typography.titleMedium else typography.titleSmall,
                h4 = minorHeading, h5 = if (journalSummary) style.copy(fontWeight = FontWeight.Medium) else minorHeading,
                h6 = if (journalSummary) typography.labelMedium.copy(fontWeight = FontWeight.SemiBold) else minorHeading,
                text = style, paragraph = style, ordered = style, bullet = style, list = style, quote = style,
                table = if (journalSummary) typography.bodySmall else style, textLink = links,
                code = style.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                inlineCode = style.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
            ),
            padding = markdownPadding(block = if (journalSummary) 8.dp else 6.dp, listItemTop = 2.dp, listItemBottom = 2.dp),
            success = { state, components, layoutModifier ->
                val blocks = remember(state.node) {
                    state.node.children.filter { it.type != MarkdownTokenTypes.EOL && it.type != MarkdownElementTypes.LINK_DEFINITION }
                }
                Column(layoutModifier) {
                    blocks.forEachIndexed { index, node ->
                        if (journalSummary && index > 0) {
                            val gap = when {
                                node.type in headings -> 18.dp
                                blocks[index - 1].type in headings -> 6.dp
                                else -> 12.dp
                            }
                            Spacer(Modifier.height(gap))
                        }
                        MarkdownElement(node, components, state.content, includeSpacer = !journalSummary && index > 0)
                    }
                }
            },
            components = markdownComponents(
                horizontalRule = {
                    if (journalSummary) HorizontalDivider(color = LocalMarkdownColors.current.dividerColor)
                    else Spacer(Modifier.height(8.dp))
                },
                image = { model ->
                    if (image != null) Text(buildAnnotatedString {
                        appendSummaryImage(model.node, model.content, references, links) { image.value = it }
                    }, style = style)
                },
                codeFence = { model ->
                    val children = model.node.children
                    if (!streaming || children.any { it.type == MarkdownTokenTypes.CODE_FENCE_END }) {
                        MarkdownCodeFence(model.content, model.node, style = model.typography.code)
                    } else {
                        val first = children.firstOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT }
                        val last = children.lastOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT }
                        if (first != null && last != null) {
                            val code = model.content.substring(first.startOffset, last.endOffset).replaceIndent()
                            MarkdownCodeBackground(
                                color = LocalMarkdownColors.current.codeBackground,
                                shape = RoundedCornerShape(LocalMarkdownDimens.current.codeBackgroundCornerSize),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            ) {
                                Text(code, Modifier.horizontalScroll(rememberScrollState())
                                    .padding(LocalMarkdownPadding.current.codeBlock), style = model.typography.code)
                            }
                        }
                    }
                },
                table = { model -> MarkdownTable(model.content, model.node, model.typography.table,
                    headerBlock = { text, node, width, textStyle -> MarkdownTableHeader(text, node, width, textStyle, maxLines = Int.MAX_VALUE) },
                    rowBlock = { text, node, width, textStyle -> MarkdownTableRow(text, node, width, textStyle, maxLines = Int.MAX_VALUE) }) },
                checkbox = { MarkdownCheckBox(it.content, it.node, it.typography.text) },
                blockQuote = { model ->
                    val components = LocalMarkdownComponents.current
                    val accent = MaterialTheme.colorScheme.primary
                    val surface = if (journalSummary) Modifier.background(colors.primaryContainer.copy(alpha = .22f),
                        RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp)) else Modifier
                    Column(Modifier.fillMaxWidth().then(surface).drawBehind {
                        val width = if (journalSummary) 2.dp.toPx() else 3.dp.toPx()
                        val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - width / 2 else width / 2
                        drawLine(if (journalSummary) accent.copy(alpha = .45f) else accent,
                            Offset(x, 0f), Offset(x, size.height), width)
                    }.padding(start = 12.dp, end = if (journalSummary) 12.dp else 0.dp)
                        .padding(vertical = if (journalSummary) 9.dp else 2.dp)) {
                        val children = model.node.children.filter { it.type != MarkdownTokenTypes.EOL &&
                            it.type != MarkdownTokenTypes.BLOCK_QUOTE }
                        children.forEachIndexed { index, child ->
                            MarkdownElement(child, components, model.content, includeSpacer = journalSummary && index > 0)
                        }
                    }
                },
            ),
            loading = {},
            error = { Text(if (highlightVocabulary) searchHighlight(content) else androidx.compose.ui.text.AnnotatedString(content), style = style) },
        )
    }
}
