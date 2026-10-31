package com.termux.terminal

/**
 * A ring buffer of [TerminalRow]s: the visible screen and the scroll history above it.
 * See [externalToInternalRow] for how a screen row maps to an index of [mLines].
 */
class TerminalBuffer(columns: Int, totalRows: Int, screenRows: Int) {

    @JvmField var mLines = arrayOfNulls<TerminalRow>(totalRows)

    /** The length of [mLines]. */
    @JvmField var mTotalRows = totalRows

    /** The number of visible rows. */
    @JvmField var mScreenRows = screenRows

    /** The number of visible columns. */
    @JvmField var mColumns = columns

    /** The number of rows in the history. */
    var activeTranscriptRows = 0
        private set

    /** The index of [mLines] where the visible screen starts. */
    private var mScreenFirstRow = 0

    init { blockSet(0, 0, columns, screenRows, ' '.code, TextStyle.NORMAL) }

    /** The history and the screen as text, with wrapped lines joined. */
    val transcriptText: String
        get() = getSelectedText(0, -activeTranscriptRows, mColumns, mScreenRows).trim()

    /** The history rows plus the screen rows. */
    val activeRows: Int
        get() = activeTranscriptRows + mScreenRows

    /**
     * The text from (selX1, selY1) to (selX2, selY2), both included.
     * joinBackLines: a wrapped row continues with no newline. joinFullLines: a row that fills the width also continues.
     */
    @JvmOverloads
    fun getSelectedText(selX1: Int, selY1: Int, selX2: Int, selY2: Int, joinBackLines: Boolean = true, joinFullLines: Boolean = false): String {
        val builder = StringBuilder()
        val columns = mColumns
        val firstRow = maxOf(selY1, -activeTranscriptRows)
        val lastRow = if (selY2 >= mScreenRows) mScreenRows - 1 else selY2

        for (row in firstRow..lastRow) {
            val x1 = if (row == firstRow) selX1 else 0
            val x2 = if (row == lastRow) minOf(selX2 + 1, columns) else columns
            val lineObject = mLines[externalToInternalRow(row)]!!
            val x1Index = lineObject.findStartOfColumn(x1)
            var x2Index = if (x2 < mColumns) lineObject.findStartOfColumn(x2) else lineObject.spaceUsed
            // The selection ends at the start of a wide character.
            if (x2Index == x1Index) x2Index = lineObject.findStartOfColumn(x2 + 1)
            val line = lineObject.mText
            var lastPrintingCharIndex = -1
            val rowLineWrap = getLineWrap(row)
            if (rowLineWrap && x2 == columns) {
                // Keep the trailing spaces of a wrapped row.
                lastPrintingCharIndex = x2Index - 1
            } else {
                for (i in x1Index until x2Index) if (line[i] != ' ') lastPrintingCharIndex = i
            }

            val len = lastPrintingCharIndex - x1Index + 1
            if (lastPrintingCharIndex != -1 && len > 0) builder.appendRange(line, x1Index, x1Index + len)

            val lineFillsWidth = lastPrintingCharIndex == x2Index - 1
            if ((!joinBackLines || !rowLineWrap) && (!joinFullLines || !lineFillsWidth) && row < lastRow && row < mScreenRows - 1) {
                builder.append('\n')
            }
        }
        return builder.toString()
    }

    /** The word at the column and row. A word can wrap over rows. Returns "" for a space or past the end. */
    fun getWordAtLocation(x: Int, y: Int): String {
        // y1 and y2: the first and last row of the wrapped line that holds row y.
        var y1 = y
        var y2 = y
        while (y1 > 0 && !getSelectedText(0, y1 - 1, mColumns, y, true, true).contains("\n")) y1--
        while (y2 < mScreenRows && !getSelectedText(0, y, mColumns, y2 + 1, true, true).contains("\n")) y2++

        val text = getSelectedText(0, y1, mColumns, y2, true, true)
        val textOffset = (y - y1) * mColumns + x
        if (textOffset >= text.length) return ""

        // x1 and x2: the last space before x and the first space after it.
        val x1 = text.lastIndexOf(' ', textOffset)
        var x2 = text.indexOf(' ', textOffset)
        if (x2 == -1) x2 = text.length
        if (x1 == x2) return ""
        return text.substring(x1 + 1, x2)
    }

    /**
     * Maps a screen row to an index of [mLines].
     * - Screen rows: -activeTranscriptRows to mScreenRows - 1. The visible screen is 0 to mScreenRows - 1.
     * - Indexes: the mScreenRows rows from mScreenFirstRow are the screen. The activeTranscriptRows rows that end
     *   at mScreenFirstRow - 1 are the history. Both wrap around the ring.
     */
    fun externalToInternalRow(externalRow: Int): Int {
        require(externalRow >= -activeTranscriptRows && externalRow <= mScreenRows) {
            "extRow=$externalRow, mScreenRows=$mScreenRows, mActiveTranscriptRows=$activeTranscriptRows"
        }
        val internalRow = mScreenFirstRow + externalRow
        return if (internalRow < 0) mTotalRows + internalRow else internalRow % mTotalRows
    }

    fun setLineWrap(row: Int) { mLines[externalToInternalRow(row)]!!.mLineWrap = true }
    fun getLineWrap(row: Int): Boolean = mLines[externalToInternalRow(row)]!!.mLineWrap
    fun clearLineWrap(row: Int) { mLines[externalToInternalRow(row)]!!.mLineWrap = false }

    /**
     * Resizes the screen. The cursor is an IntArray of (column, row): it changes to the new cursor position.
     * Only the row count changed: a fast move of the screen start. The column count changed: a reflow of all text.
     */
    fun resize(newColumns: Int, newRows: Int, newTotalRows: Int, cursor: IntArray, currentStyle: Long, altScreen: Boolean) {
        // newRows > mTotalRows does not normally occur: mTotalRows is the history size.
        if (newColumns == mColumns && newRows <= mTotalRows) {
            var shiftDownOfTopRow = mScreenRows - newRows
            if (shiftDownOfTopRow > 0 && shiftDownOfTopRow < mScreenRows) {
                // Fewer rows. Drop the blank rows below the cursor first.
                for (i in mScreenRows - 1 downTo 1) {
                    if (cursor[1] >= i) break
                    val r = externalToInternalRow(i)
                    val line = mLines[r]
                    if (line == null || line.isBlank()) {
                        if (--shiftDownOfTopRow == 0) break
                    }
                }
            } else if (shiftDownOfTopRow < 0) {
                // More rows. Move the screen up only as far as the history goes.
                val actualShift = maxOf(shiftDownOfTopRow, -activeTranscriptRows)
                if (shiftDownOfTopRow != actualShift) {
                    // Clear the new rows that do not come from the history.
                    for (i in 0 until actualShift - shiftDownOfTopRow) {
                        allocateFullLineIfNecessary((mScreenFirstRow + mScreenRows + i) % mTotalRows).clear(currentStyle)
                    }
                    shiftDownOfTopRow = actualShift
                }
            }
            mScreenFirstRow += shiftDownOfTopRow
            mScreenFirstRow = if (mScreenFirstRow < 0) mScreenFirstRow + mTotalRows else mScreenFirstRow % mTotalRows
            mTotalRows = newTotalRows
            activeTranscriptRows = if (altScreen) 0 else maxOf(0, activeTranscriptRows + shiftDownOfTopRow)
            cursor[1] -= shiftDownOfTopRow
            mScreenRows = newRows
        } else {
            val oldLines = mLines
            mLines = Array(newTotalRows) { TerminalRow(newColumns, currentStyle) }

            val oldActiveTranscriptRows = activeTranscriptRows
            val oldScreenFirstRow = mScreenFirstRow
            val oldScreenRows = mScreenRows
            val oldTotalRows = mTotalRows
            mTotalRows = newTotalRows
            mScreenRows = newRows
            activeTranscriptRows = 0
            mScreenFirstRow = 0
            mColumns = newColumns

            var newCursorRow = -1
            var newCursorColumn = -1
            val oldCursorRow = cursor[1]
            val oldCursorColumn = cursor[0]
            var newCursorPlaced = false

            var currentOutputExternalRow = 0
            var currentOutputExternalColumn = 0

            // Copy each character of the old state. Skip blank rows only at the end, as the fast resize does:
            // count the skipped rows, and add them back when a row with text follows.
            var skippedBlankLines = 0
            for (externalOldRow in -oldActiveTranscriptRows until oldScreenRows) {
                // externalToInternalRow() for the old state.
                var internalOldRow = oldScreenFirstRow + externalOldRow
                internalOldRow = if (internalOldRow < 0) oldTotalRows + internalOldRow else internalOldRow % oldTotalRows

                val oldLine = oldLines[internalOldRow]
                val cursorAtThisRow = externalOldRow == oldCursorRow
                // Do not skip the row of the cursor.
                if (oldLine == null || ((newCursorPlaced || !cursorAtThisRow) && oldLine.isBlank())) {
                    skippedBlankLines++
                    continue
                } else if (skippedBlankLines > 0) {
                    repeat(skippedBlankLines) {
                        if (currentOutputExternalRow == mScreenRows - 1) scrollDownOneLine(0, mScreenRows, currentStyle)
                        else currentOutputExternalRow++
                        currentOutputExternalColumn = 0
                    }
                    skippedBlankLines = 0
                }

                var lastNonSpaceIndex = 0
                var justToCursor = false
                if (cursorAtThisRow || oldLine.mLineWrap) {
                    // Take the whole row: the cursor is on it, or it wraps.
                    lastNonSpaceIndex = oldLine.spaceUsed
                    if (cursorAtThisRow) justToCursor = true
                } else {
                    for (i in 0 until oldLine.spaceUsed) if (oldLine.mText[i] != ' ') lastNonSpaceIndex = i + 1
                }

                var currentOldCol = 0
                var styleAtCol = 0L
                // The loop goes over UTF-16 chars, not columns.
                var i = 0
                while (i < lastNonSpaceIndex) {
                    val c = oldLine.mText[i]
                    val codePoint = if (Character.isHighSurrogate(c)) Character.toCodePoint(c, oldLine.mText[++i]) else c.code
                    val displayWidth = WcWidth.width(codePoint)
                    // A zero-width char keeps the last style.
                    if (displayWidth > 0) styleAtCol = oldLine.getStyle(currentOldCol)

                    // Wrap the line if necessary.
                    if (currentOutputExternalColumn + displayWidth > mColumns) {
                        setLineWrap(currentOutputExternalRow)
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--
                            scrollDownOneLine(0, mScreenRows, currentStyle)
                        } else {
                            currentOutputExternalRow++
                        }
                        currentOutputExternalColumn = 0
                    }

                    val offsetDueToCombiningChar = if (displayWidth <= 0 && currentOutputExternalColumn > 0) 1 else 0
                    setChar(currentOutputExternalColumn - offsetDueToCombiningChar, currentOutputExternalRow, codePoint, styleAtCol)

                    if (displayWidth > 0) {
                        if (oldCursorRow == externalOldRow && oldCursorColumn == currentOldCol) {
                            newCursorColumn = currentOutputExternalColumn
                            newCursorRow = currentOutputExternalRow
                            newCursorPlaced = true
                        }
                        currentOldCol += displayWidth
                        currentOutputExternalColumn += displayWidth
                        if (justToCursor && newCursorPlaced) break
                    }
                    i++
                }
                // The old row is copied. Start a new row if the old row did not wrap.
                if (externalOldRow != oldScreenRows - 1 && !oldLine.mLineWrap) {
                    if (currentOutputExternalRow == mScreenRows - 1) {
                        if (newCursorPlaced) newCursorRow--
                        scrollDownOneLine(0, mScreenRows, currentStyle)
                    } else {
                        currentOutputExternalRow++
                    }
                    currentOutputExternalColumn = 0
                }
            }

            cursor[0] = newCursorColumn
            cursor[1] = newCursorRow
        }

        // The cursor scrolled off the screen.
        if (cursor[0] < 0 || cursor[1] < 0) {
            cursor[0] = 0
            cursor[1] = 0
        }
    }

    /** Moves len rows from srcInternal one row down in the ring. The overwritten row goes to the top of the block. */
    private fun blockCopyLinesDown(srcInternal: Int, len: Int) {
        if (len == 0) return
        val totalRows = mTotalRows
        val start = len - 1
        val lineToBeOverWritten = mLines[(srcInternal + start + 1) % totalRows]
        for (i in start downTo 0) mLines[(srcInternal + i + 1) % totalRows] = mLines[(srcInternal + i) % totalRows]
        mLines[srcInternal % totalRows] = lineToBeOverWritten
    }

    /**
     * Scrolls the rows from topMargin to bottomMargin (exclusive) up one row, into the history.
     * (0, 24) scrolls a whole 24-row screen. The new blank row gets the style.
     */
    fun scrollDownOneLine(topMargin: Int, bottomMargin: Int, style: Long) {
        require(topMargin <= bottomMargin - 1 && topMargin >= 0 && bottomMargin <= mScreenRows) {
            "topMargin=$topMargin, bottomMargin=$bottomMargin, mScreenRows=$mScreenRows"
        }
        // The rows above topMargin and below bottomMargin move down one row, so that they stay in place on the screen.
        blockCopyLinesDown(mScreenFirstRow, topMargin)
        blockCopyLinesDown(externalToInternalRow(bottomMargin), mScreenRows - bottomMargin)

        mScreenFirstRow = (mScreenFirstRow + 1) % mTotalRows
        if (activeTranscriptRows < mTotalRows - mScreenRows) activeTranscriptRows++

        // Clear the new row above the bottom margin.
        val blankRow = externalToInternalRow(bottomMargin - 1)
        val line = mLines[blankRow]
        if (line == null) mLines[blankRow] = TerminalRow(mColumns, style) else line.clear(style)
    }

    /**
     * Copies a block of characters. The source and the destination can overlap.
     * Both must be inside the screen, or the function throws IllegalArgumentException.
     */
    fun blockCopy(sx: Int, sy: Int, w: Int, h: Int, dx: Int, dy: Int) {
        if (w == 0) return
        require(!(sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows || dx < 0 || dx + w > mColumns || dy < 0 || dy + h > mScreenRows))
        val copyingUp = sy > dy
        for (y in 0 until h) {
            val y2 = if (copyingUp) y else h - (y + 1)
            val sourceRow = allocateFullLineIfNecessary(externalToInternalRow(sy + y2))
            allocateFullLineIfNecessary(externalToInternalRow(dy + y2)).copyInterval(sourceRow, sx, sx + w, dx)
        }
    }

    /** Sets a block to one code point. The block must be inside the screen. Use 32 (a space) to clear it. */
    fun blockSet(sx: Int, sy: Int, w: Int, h: Int, `val`: Int, style: Long) {
        require(!(sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows)) {
            "Illegal arguments! blockSet($sx, $sy, $w, $h, $`val`, $mColumns, $mScreenRows)"
        }
        for (y in 0 until h) for (x in 0 until w) setChar(sx + x, sy + y, `val`, style)
    }

    fun allocateFullLineIfNecessary(row: Int): TerminalRow =
        mLines[row] ?: TerminalRow(mColumns, 0).also { mLines[row] = it }

    fun setChar(column: Int, row: Int, codePoint: Int, style: Long) {
        require(!(row < 0 || row >= mScreenRows || column < 0 || column >= mColumns)) {
            "TerminalBuffer.setChar(): row=$row, column=$column, mScreenRows=$mScreenRows, mColumns=$mColumns"
        }
        allocateFullLineIfNecessary(externalToInternalRow(row)).setChar(column, codePoint, style)
    }

    fun getStyleAt(externalRow: Int, column: Int): Long =
        allocateFullLineIfNecessary(externalToInternalRow(externalRow)).getStyle(column)

    /** DECCARA and DECRARA (https://vt100.net/docs/vt510-rm/DECCARA): set, clear or reverse effect bits in an area. */
    fun setOrClearEffect(
        bits: Int, setOrClear: Boolean, reverse: Boolean, rectangular: Boolean, leftMargin: Int, rightMargin: Int,
        top: Int, left: Int, bottom: Int, right: Int,
    ) {
        for (y in top until bottom) {
            val line = mLines[externalToInternalRow(y)]!!
            val startOfLine = if (rectangular || y == top) left else leftMargin
            val endOfLine = if (rectangular || y + 1 == bottom) right else rightMargin
            for (x in startOfLine until endOfLine) {
                val currentStyle = line.getStyle(x)
                val foreColor = TextStyle.decodeForeColor(currentStyle)
                val backColor = TextStyle.decodeBackColor(currentStyle)
                var effect = TextStyle.decodeEffect(currentStyle)
                effect = when {
                    reverse -> (effect and bits.inv()) or (bits and effect.inv())
                    setOrClear -> effect or bits
                    else -> effect and bits.inv()
                }
                line.mStyle[x] = TextStyle.encode(foreColor, backColor, effect)
            }
        }
    }

    fun clearTranscript() {
        if (mScreenFirstRow < activeTranscriptRows) {
            mLines.fill(null, mTotalRows + mScreenFirstRow - activeTranscriptRows, mTotalRows)
            mLines.fill(null, 0, mScreenFirstRow)
        } else {
            mLines.fill(null, mScreenFirstRow - activeTranscriptRows, mScreenFirstRow)
        }
        activeTranscriptRows = 0
    }
}
