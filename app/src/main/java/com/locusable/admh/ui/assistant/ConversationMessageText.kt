package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.mikepenz.markdown.model.rememberMarkdownState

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
    val summaryHeading = if (journalSummary) style.copy(
        fontSize = 17.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
    ) else null
    val subheading = summaryHeading?.copy(fontSize = 15.sp, lineHeight = 23.sp)
    val minorHeading = if (journalSummary) style.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.titleSmall
    val terms = if (highlightVocabulary) LocalHighlightVocabulary.current else emptyMap()
    val darkTheme = highlightDarkTheme()
    val annotator = remember(terms, darkTheme) {
        if (terms.isEmpty()) markdownAnnotator() else markdownAnnotator { source, node ->
            if (node.type != MarkdownTokenTypes.TEXT) false else {
                val text = node.getUnescapedTextInNode(source)
                val offset = length
                append(text)
                addVocabularyHighlights(text, terms, darkTheme, offset)
                true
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
            colors = markdownColor(
                text = MaterialTheme.colorScheme.onSurface,
                dividerColor = Color.Transparent,
            ),
            typography = markdownTypography(
                h1 = summaryHeading ?: MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                h2 = subheading ?: MaterialTheme.typography.titleMedium,
                h3 = minorHeading, h4 = minorHeading, h5 = minorHeading, h6 = minorHeading,
                text = style, paragraph = style, ordered = style, bullet = style, list = style, quote = style,
                table = style,
                code = style.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                inlineCode = style.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
            ),
            padding = markdownPadding(block = if (journalSummary) 8.dp else 6.dp, listItemTop = 2.dp, listItemBottom = 2.dp),
            success = { state, components, layoutModifier ->
                val blocks = remember(state.node) {
                    state.node.children.filter { it.type != MarkdownTokenTypes.EOL }
                }
                Column(layoutModifier) {
                    blocks.forEachIndexed { index, node ->
                        MarkdownElement(node, components, state.content, includeSpacer = index > 0)
                    }
                }
            },
            components = markdownComponents(
                horizontalRule = { Spacer(Modifier.height(8.dp)) },
                image = {},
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
                    Column(Modifier.fillMaxWidth().drawBehind {
                        val width = if (journalSummary) 2.dp.toPx() else 3.dp.toPx()
                        val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - width / 2 else width / 2
                        drawLine(if (journalSummary) accent.copy(alpha = .45f) else accent,
                            Offset(x, 0f), Offset(x, size.height), width)
                    }.padding(start = 12.dp, top = 2.dp, bottom = 2.dp)) {
                        model.node.children.forEach { child ->
                            MarkdownElement(child, components, model.content, includeSpacer = false)
                        }
                    }
                },
            ),
            loading = {},
            error = { Text(if (highlightVocabulary) searchHighlight(content) else androidx.compose.ui.text.AnnotatedString(content), style = style) },
        )
    }
}
