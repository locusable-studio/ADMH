package com.locusable.admh.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.theme.panel

@Composable
internal fun AppFieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
}

@Composable
internal fun AppSearchField(
    query: String, hint: String, modifier: Modifier = Modifier, autoFocus: Boolean = false, onQuery: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (autoFocus && query.isEmpty()) input.requestFocus() }
    AppTextField(query, onQuery, modifier.focusRequester(input),
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        shape = CircleShape,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        trailingIcon = {
            if (query.isNotEmpty()) IconButton({ onQuery(""); input.requestFocus(); keyboard?.show() }) {
                AppIcon(R.drawable.ic_close, appText(R.string.j_close_search))
            } else AppIcon(R.drawable.ic_search)
        })
}

@Composable
internal fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    trailingIcon: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    isError: Boolean = false,
    shape: Shape = AppShapes.control,
) {
    val interactions = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused = interactions.collectIsFocusedAsState().value
    val borderColor = animateColorAsState(when {
        !enabled -> MaterialTheme.colorScheme.outlineVariant
        isError -> MaterialTheme.colorScheme.error
        focused -> MaterialTheme.colorScheme.primary.copy(alpha = .68f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }, label = "Field outline")
    TextField(
        value = value, onValueChange = onValueChange,
        modifier = modifier.border(1.dp, borderColor.value, shape),
        interactionSource = interactions,
        enabled = enabled, singleLine = singleLine, isError = isError,
        placeholder = placeholder, trailingIcon = trailingIcon,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
        minLines = minLines, maxLines = maxLines,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.panel,
            unfocusedContainerColor = MaterialTheme.colorScheme.panel,
            errorContainerColor = MaterialTheme.colorScheme.panel,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
    )
}
