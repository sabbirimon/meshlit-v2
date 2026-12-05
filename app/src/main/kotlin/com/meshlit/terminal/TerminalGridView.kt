package com.meshlit.terminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlit.terminal.vt.Attr
import com.meshlit.terminal.vt.Color as VtColor
import com.meshlit.terminal.vt.Cursor
import com.meshlit.terminal.vt.Row
import com.meshlit.terminal.vt.Screen
import kotlin.math.max
import kotlin.math.min

/**
 * The terminal grid, drawn on a canvas.
 *
 * The earlier implementation rendered the screen as a `LazyColumn` of
 * `Text` rows. That has two problems a real terminal cannot have:
 *
 *  - The cursor was never drawn. The row renderer referenced the
 *    cursor coordinates so Compose would recompose, but nothing
 *    painted them, so the user could not see where they were typing.
 *  - A `Text` row lays out its own glyphs. The emulator's grid is
 *    fixed-width by definition — every cell is the same width, so a
 *    wide glyph (CJK, emoji) occupies two cells and the columns
 *    after it must not shift. Text layout cannot guarantee that.
 *
 * Drawing the grid directly fixes both: the cursor is painted as
 * part of the grid, and each cell is placed at its own column, so a
 * double-width glyph occupies exactly the two cells the emulator
 * says it does.
 *
 * The renderer walks the emulator's cells once per frame, so the
 * cost is proportional to the grid size (80×24 by default), not to
 * the length of the output.
 */
@Composable
fun TerminalGridView(
    screen: Screen,
    onSend: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    /** The background behind the grid. */
    background: Color = Color(0xFF101114),
    /** The default foreground colour. */
    foreground: Color = Color(0xFFE5E5E5),
) {
    val state by screen.state.collectAsState()
    var input by remember { mutableStateOf("") }

    val cellWidth = 9.sp
    val cellHeight = 18.sp
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cellWidthPx = with(density) { cellWidth.toPx() }
    val cellHeightPx = with(density) { cellHeight.toPx() }
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    // The grid's size in pixels is derived from the cell size, not
    // from a multiplication of two TextUnits — `sp * Int` is not an
    // operator in Compose, so the conversion happens once, here.
    val cellWidthDp = with(density) { cellWidth.toDp() }
    val cellHeightDp = with(density) { cellHeight.toDp() }
    val gridWidth = cellWidthDp * screen.cols
    // The whole buffer is drawn, scrollback included, so the canvas
    // is as tall as the visible rows plus the history above them.
    val visibleRows = screen.visibleRows()
    val gridHeight = cellHeightDp * visibleRows.size.coerceAtLeast(screen.rows)

    // The view follows the tail, the way a terminal does: new output
    // scrolls into view unless the user has scrolled up to read
    // something. The check is on the *old* scroll position, because
    // `vScroll.maxValue` has not been updated yet when the effect
    // runs.
    LaunchedEffect(state) {
        val atBottom = vScroll.value >= vScroll.maxValue - cellHeightPx
        if (atBottom) vScroll.scrollTo(vScroll.maxValue)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(background)
                .verticalScroll(vScroll)
                .horizontalScroll(hScroll),
        ) {
            Canvas(
                modifier = Modifier
                    .width(gridWidth)
                    .height(gridHeight),
            ) {
                drawGrid(
                    screen = screen,
                    rows = visibleRows,
                    cellWidth = cellWidthPx,
                    cellHeight = cellHeightPx,
                    defaultForeground = foreground,
                    background = background,
                )
            }
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "$",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontFamily = FontFamily.Monospace,
                        fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            val toRun = input
                            input = ""
                            if (toRun.isNotBlank()) onSend(toRun)
                        },
                    ),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Filled.CleaningServices,
                        contentDescription = "Clear",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = {
                        val toRun = input
                        input = ""
                        if (toRun.isNotBlank()) onSend(toRun)
                    },
                    enabled = input.isNotBlank(),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "Send",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * Paints the emulator's grid.
 *
 * The cursor is painted here rather than in a separate composable,
 * because it has to be *in* the cell: a block cursor replaces the
 * cell's glyph and background, a bar cursor is a stripe on the
 * left edge, an underline is a stripe on the bottom edge, and a
 * hollow block is an outline. Drawing it in the same pass as the
 * cell means the cursor covers the glyph, which is what a block
 * cursor is.
 *
 * @param rows The rows to draw — the scrollback followed by the
 *   active page.
 */
private fun DrawScope.drawGrid(
    screen: Screen,
    rows: List<Row>,
    cellWidth: Float,
    cellHeight: Float,
    defaultForeground: Color,
    background: Color,
) {
    val cursor = screen.cursor
    // The cursor lives in the active page, which is the last
    // `screen.rows` rows of the buffer. Its absolute row is
    // therefore the index of the active page within `rows`.
    val activePageStart = (rows.size - screen.rows).coerceAtLeast(0)
    val cursorOnGrid = cursor.visible &&
        cursor.row in 0 until screen.rows &&
        cursor.col in 0 until screen.cols

    for (rowIndex in rows.indices) {
        val row = rows[rowIndex]
        val top = rowIndex * cellHeight
        for (colIndex in 0 until row.cols) {
            val cell = row[colIndex]
            val left = colIndex * cellWidth
            val isCursorCell = cursorOnGrid &&
                rowIndex == activePageStart + cursor.row &&
                cursor.col == colIndex

            val attr = cell.attr
            val fg = attrToColor(attr.fg, defaultForeground)
            val bg = attrToColor(attr.bg, background)
            // The default background is "transparent", which means the
            // screen background shows through rather than black.
            val cellBg = if (attr.bg == VtColor.None) background else bg

            if (isCursorCell && cursor.style == Cursor.Style.Block) {
                // A block cursor inverts the cell: the glyph is drawn
                // in the background colour over the foreground colour.
                drawRect(
                    color = fg,
                    topLeft = Offset(left, top),
                    size = Size(cellWidth, cellHeight),
                )
                val codepoint = cell.codepoint
                if (codepoint != 0) {
                    drawGlyph(
                        codepoint = codepoint,
                        left = left,
                        top = top,
                        cellWidth = cellWidth,
                        cellHeight = cellHeight,
                        color = cellBg,
                        bold = attr.flags and Attr.BOLD != 0,
                    )
                }
                continue
            }

            if (cellBg != background) {
                drawRect(
                    color = cellBg,
                    topLeft = Offset(left, top),
                    size = Size(cellWidth, cellHeight),
                )
            }

            val codepoint = cell.codepoint
            if (codepoint != 0) {
                drawGlyph(
                    codepoint = codepoint,
                    left = left,
                    top = top,
                    cellWidth = cellWidth,
                    cellHeight = cellHeight,
                    color = fg,
                    bold = attr.flags and Attr.BOLD != 0,
                )
            }

            if (isCursorCell) {
                when (cursor.style) {
                    Cursor.Style.Bar -> drawRect(
                        color = fg,
                        topLeft = Offset(left, top),
                        size = Size(max(1f, cellWidth * 0.12f), cellHeight),
                    )
                    Cursor.Style.Underline -> drawRect(
                        color = fg,
                        topLeft = Offset(left, top + cellHeight - max(1f, cellHeight * 0.1f)),
                        size = Size(cellWidth, max(1f, cellHeight * 0.1f)),
                    )
                    Cursor.Style.BlockHollow -> {
                        val thickness = max(1f, cellHeight * 0.08f)
                        drawRect(
                            color = fg,
                            topLeft = Offset(left, top),
                            size = Size(cellWidth, thickness),
                        )
                        drawRect(
                            color = fg,
                            topLeft = Offset(left, top + cellHeight - thickness),
                            size = Size(cellWidth, thickness),
                        )
                        drawRect(
                            color = fg,
                            topLeft = Offset(left, top),
                            size = Size(thickness, cellHeight),
                        )
                        drawRect(
                            color = fg,
                            topLeft = Offset(left + cellWidth - thickness, top),
                            size = Size(thickness, cellHeight),
                        )
                    }
                    Cursor.Style.Block -> Unit
                }
            }
        }
    }
}

/**
 * Paints one glyph.
 *
 * The glyph is drawn with the canvas's text API rather than as a
 * `Text` composable, so the cell grid stays a single draw pass.
 */
private fun DrawScope.drawGlyph(
    codepoint: Int,
    left: Float,
    top: Float,
    cellWidth: Float,
    cellHeight: Float,
    color: Color,
    bold: Boolean,
) {
    val character = String(Character.toChars(codepoint))
    // Compose's DrawScope text measuring needs a TextMeasurer, which
    // is not available inside a plain Canvas lambda. The character is
    // drawn with the platform canvas instead.
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true
        this.color = color.toArgb()
        textSize = cellHeight * 0.8f
        typeface = android.graphics.Typeface.MONOSPACE
        if (bold) {
            this.isFakeBoldText = true
        }
    }
    val metrics = paint.fontMetrics
    val baseline = top + cellHeight / 2f - (metrics.ascent + metrics.descent) / 2f
    drawContext.canvas.nativeCanvas.drawText(character, left, baseline, paint)
}

/** The colour a cell's foreground or background resolves to. */
private fun attrToColor(color: VtColor, fallback: Color): Color {
    if (color == VtColor.None) return fallback
    val rgb = VtColor.resolve(color, VtColor.STANDARD_PALETTE)
    return Color(0xFF000000.toInt() or rgb)
}

/** Converts a Compose colour to an Android ARGB int. */
private fun Color.toArgb(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(),
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)
