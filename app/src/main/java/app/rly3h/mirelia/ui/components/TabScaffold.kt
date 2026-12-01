package app.rly3h.mirelia.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.SortOrder
import app.rly3h.mirelia.ui.nav.screenTag

/**
 * A tab screen: a large title that collapses on scroll, [actions], and the Settings action.
 * With a [search] state the bar also offers Search, which turns it into a field editing that
 * state; closing the field clears it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TabScaffold(
    @StringRes title: Int,
    key: NavKey,
    onOpenSettings: () -> Unit,
    search: TextFieldState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // A query restored after recreation reopens the field it was typed in.
    var searching by rememberSaveable { mutableStateOf(search?.text?.isNotEmpty() == true) }
    // Not saved: a field restored on returning from a detail screen must not pop the keyboard up again.
    var focusOnOpen by remember { mutableStateOf(false) }
    val closeSearch = {
        search?.clearText()
        searching = false
    }
    if (searching) {
        NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = closeSearch)
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).testTag(screenTag(key)),
        topBar = {
            if (searching && search != null) {
                TopAppBar(
                    title = { SearchField(search, focusOnOpen) },
                    navigationIcon = {
                        IconButton(onClick = closeSearch) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                        }
                    },
                    actions = {
                        if (search.text.isNotEmpty()) {
                            IconButton(onClick = { search.clearText() }) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                            }
                        }
                        actions()
                    },
                )
            } else {
                LargeFlexibleTopAppBar(
                    title = { Text(stringResource(title)) },
                    actions = {
                        if (search != null) {
                            IconButton(onClick = {
                                searching = true
                                focusOnOpen = true
                            }) {
                                Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search))
                            }
                        }
                        actions()
                        IconButton(onClick = onOpenSettings) {
                            Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        // The shell's bottom bar already consumes the navigation-bar inset.
        contentWindowInsets = WindowInsets(0),
        content = content,
    )
}

@Composable
private fun SearchField(state: TextFieldState, requestFocus: Boolean) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        state = state,
        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        textStyle = textStyle,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // The list filters as the user types, so the Search key only gets the keyboard out of the way.
        onKeyboardAction = { keyboard?.hide() },
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorator = { innerTextField ->
            Box {
                if (state.text.isEmpty()) {
                    Text(stringResource(R.string.search), style = textStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                }
                innerTextField()
            }
        },
    )
    LaunchedEffect(Unit) { if (requestFocus) focusRequester.requestFocus() }
}

/**
 * The Sort action: one entry per field in [fields] (none when there is only one), then
 * Ascending and Descending. The current choices carry a check mark.
 */
@Composable
fun <F : Enum<F>> SortAction(fields: List<Pair<F, Int>>, order: SortOrder<F>, onChange: (SortOrder<F>) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val choose = { value: SortOrder<F> ->
        open = false
        onChange(value)
    }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_sort), stringResource(R.string.sort))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (fields.size > 1) {
                fields.forEach { (field, label) ->
                    SortMenuItem(label, order.field == field) { choose(order.copy(field = field)) }
                }
                HorizontalDivider()
            }
            SortMenuItem(R.string.sort_ascending, !order.descending) { choose(order.copy(descending = false)) }
            SortMenuItem(R.string.sort_descending, order.descending) { choose(order.copy(descending = true)) }
        }
    }
}

@Composable
private fun SortMenuItem(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        onClick = onClick,
        trailingIcon = if (selected) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
        modifier = Modifier.semantics { this.selected = selected },
    )
}

/** Passes the text of [search] to [onQueryChange] now and on every change. */
@Composable
fun QueryEffect(search: TextFieldState, onQueryChange: (String) -> Unit) {
    val latest by rememberUpdatedState(onQueryChange)
    LaunchedEffect(search) { snapshotFlow { search.text.toString() }.collect { latest(it) } }
}
