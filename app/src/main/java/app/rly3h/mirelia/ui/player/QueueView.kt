package app.rly3h.mirelia.ui.player

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playback.QueueItem
import app.rly3h.mirelia.ui.components.ArtworkThumb

internal const val QUEUE_VIEW_TAG = "queueView"
internal const val QUEUE_CURRENT_TAG = "queueCurrent"
internal fun queueRowTag(id: String) = "queueRow:$id"

// The lazy list key of the current row; the other rows are keyed by their String id.
private const val CURRENT_KEY = 0

/**
 * The play queue: the current item first, then what plays after it, in [queue]'s order (the
 * shuffle order while shuffle is on). A tap jumps to a row, a swipe removes it, and a drag on
 * its handle moves it. While [shuffle] is on there is no reordering: moving an item changes
 * the playlist order, not the order they play in.
 *
 * Indices passed to [onJumpTo], [onMove] and [onRemove] are playlist indices ([QueueItem.index]).
 * Each row also offers the same edits as accessibility actions.
 */
@Composable
fun QueueView(
    queue: List<QueueItem>,
    currentIndex: Int,
    shuffle: Boolean,
    onJumpTo: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val position = queue.indexOfFirst { it.index == currentIndex }
    val current = queue.getOrNull(position)
    val upNext = remember(queue, position) { if (position < 0) emptyList() else queue.subList(position + 1, queue.size).toList() }
    // What the list shows; it differs from upNext while a row is being dragged.
    var order by remember(upNext) { mutableStateOf(upNext) }

    val listState = rememberLazyListState()
    var draggedId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragStart by remember { mutableIntStateOf(-1) }
    // The drag handlers outlive recompositions, so they read these instead of the arguments.
    val latestUpNext by rememberUpdatedState(upNext)
    val latestOnMove by rememberUpdatedState(onMove)

    LazyColumn(modifier.testTag(QUEUE_VIEW_TAG), state = listState) {
        if (current != null) {
            item(key = CURRENT_KEY) {
                ListItem(
                    headlineContent = { Text(current.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = artistLine(current),
                    leadingContent = { ArtworkThumb(current.artworkPath, Modifier.size(48.dp)) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.clip(MaterialTheme.shapes.large).testTag(QUEUE_CURRENT_TAG),
                )
            }
        }
        items(order, key = { it.id }) { item ->
            val dragged = item.id == draggedId
            val slot = upNext.indexOfFirst { it.id == item.id }
            val dragModifier = Modifier.pointerInput(item.id) {
                detectDragGestures(
                    onDragStart = {
                        draggedId = item.id
                        dragStart = latestUpNext.indexOfFirst { it.id == item.id }
                        dragOffset = 0f
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        dragOffset += amount.y
                        val rows = listState.layoutInfo.visibleItemsInfo
                        val row = rows.firstOrNull { it.key == draggedId } ?: return@detectDragGestures
                        val center = row.offset + row.size / 2f + dragOffset
                        val over = rows.firstOrNull {
                            it.key is String && it.key != draggedId && center >= it.offset && center < it.offset + it.size
                        } ?: return@detectDragGestures
                        val from = order.indexOfFirst { it.id == draggedId }
                        val to = order.indexOfFirst { it.id == over.key }
                        order = order.toMutableList().apply { add(to, removeAt(from)) }
                        // The row moves to the other one's place; keep it under the finger.
                        dragOffset += row.offset - over.offset
                    },
                    onDragEnd = {
                        val to = order.indexOfFirst { it.id == draggedId }
                        if (dragStart >= 0 && to >= 0 && to != dragStart) {
                            latestOnMove(latestUpNext[dragStart].index, latestUpNext[to].index)
                        }
                        draggedId = null
                        dragOffset = 0f
                    },
                    onDragCancel = {
                        order = latestUpNext
                        draggedId = null
                        dragOffset = 0f
                    },
                )
            }
            UpNextRow(
                item = item,
                onJumpTo = { onJumpTo(item.index) },
                onRemove = { onRemove(item.index) },
                onMoveUp = if (!shuffle && slot > 0) ({ onMove(item.index, upNext[slot - 1].index) }) else null,
                onMoveDown = if (!shuffle && slot in 0 until upNext.lastIndex) ({ onMove(item.index, upNext[slot + 1].index) }) else null,
                dragHandle = if (shuffle) null else ({ DragHandle(dragModifier) }),
                modifier = Modifier
                    .animateItem(placementSpec = if (dragged) null else spring())
                    .zIndex(if (dragged) 1f else 0f)
                    .graphicsLayer { translationY = if (dragged) dragOffset else 0f },
            )
        }
    }
}

@Composable
private fun UpNextRow(
    item: QueueItem,
    onJumpTo: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    dragHandle: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val moveUp = stringResource(R.string.move_up)
    val moveDown = stringResource(R.string.move_down)
    val remove = stringResource(R.string.remove_from_queue)
    // Ids repeat for a file queued twice: after one copy is swiped away, the other takes over its
    // id and row, so the swipe state is tied to the playlist index as well.
    val swipe = key(item.index) { rememberSwipeToDismissBoxState() }
    SwipeToDismissBox(
        state = swipe,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(painterResource(R.drawable.ic_delete), null, tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
        onDismiss = { onRemove() },
        modifier = modifier,
    ) {
        ListItem(
            headlineContent = { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = artistLine(item),
            leadingContent = { ArtworkThumb(item.artworkPath, Modifier.size(48.dp)) },
            trailingContent = dragHandle,
            modifier = Modifier
                .testTag(queueRowTag(item.id))
                .semantics {
                    customActions = listOfNotNull(
                        onMoveUp?.let { CustomAccessibilityAction(moveUp) { it(); true } },
                        onMoveDown?.let { CustomAccessibilityAction(moveDown) { it(); true } },
                        CustomAccessibilityAction(remove) { onRemove(); true },
                    )
                }
                .clickable(onClick = onJumpTo),
        )
    }
}

@Composable
private fun DragHandle(modifier: Modifier) {
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_drag_handle), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun artistLine(item: QueueItem): (@Composable () -> Unit)? =
    if (item.artist.isEmpty()) null else ({ Text(item.artist, maxLines = 1, overflow = TextOverflow.Ellipsis) })
