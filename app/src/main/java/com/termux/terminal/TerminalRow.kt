package com.termux.terminal

/**
 * One row of the terminal: a fixed number of columns. The text is a UTF-16 array, [mText], for fast drawing.
 * A column holds one character and its combining marks. A wide character uses 2 columns.
 */
class TerminalRow(private val mColumns: Int, style: Long) {

    /** The text of the row. It can be longer than [spaceUsed]. */
    @JvmField var mText = CharArray((SPARE_CAPACITY_FACTOR * mColumns).toInt())

    /** The number of UTF-16 chars of [mText] in use. */
    var spaceUsed = 0
        private set

    /** True if the text ran past the end of the row and continues on the next row. */
    @JvmField var mLineWrap = false

    /** The style bits of each column. See [TextStyle]. */
    @JvmField val mStyle = LongArray(mColumns)

    /** False while every char has width 1 and no surrogates. Then a column is one index of [mText]. */
    private var mHasNonOneWidthOrSurrogateChars = false

    init { clear(style) }

    /** MeowTTY: the styles of the columns, read only. The renderer compares them to find rows that did not change. */
    fun styles(): LongArray = mStyle

    /** Copies columns sourceX1 until sourceX2 (exclusive) of the line to this row, from column destinationX. */
    fun copyInterval(line: TerminalRow, sourceX1: Int, sourceX2: Int, destinationX: Int) {
        var srcX = sourceX1
        var dstX = destinationX
        mHasNonOneWidthOrSurrogateChars = mHasNonOneWidthOrSurrogateChars or line.mHasNonOneWidthOrSurrogateChars
        val x1 = line.findStartOfColumn(srcX)
        val x2 = line.findStartOfColumn(sourceX2)
        var startingFromSecondHalfOfWideChar = srcX > 0 && line.wideDisplayCharacterStartingAt(srcX - 1)
        val sourceChars = if (this === line) line.mText.copyOf() else line.mText
        var latestNonCombiningWidth = 0
        var i = x1
        while (i < x2) {
            val sourceChar = sourceChars[i]
            var codePoint = if (Character.isHighSurrogate(sourceChar)) Character.toCodePoint(sourceChar, sourceChars[++i]) else sourceChar.code
            if (startingFromSecondHalfOfWideChar) {
                // The second half of a wide character copies as a space.
                codePoint = ' '.code
                startingFromSecondHalfOfWideChar = false
            }
            val w = WcWidth.width(codePoint)
            if (w > 0) {
                dstX += latestNonCombiningWidth
                srcX += latestNonCombiningWidth
                latestNonCombiningWidth = w
            }
            setChar(dstX, codePoint, line.getStyle(srcX))
            i++
        }
    }

    /** The index in [mText] where the column starts. The column can be the second half of a wide character. */
    fun findStartOfColumn(column: Int): Int {
        if (column == mColumns) return spaceUsed
        var currentColumn = 0
        var currentCharIndex = 0
        while (true) {
            var newCharIndex = currentCharIndex
            val c = mText[newCharIndex++]
            val codePoint = if (Character.isHighSurrogate(c)) Character.toCodePoint(c, mText[newCharIndex++]) else c.code
            val wcwidth = WcWidth.width(codePoint)
            if (wcwidth > 0) {
                currentColumn += wcwidth
                if (currentColumn == column) {
                    // Skip the combining chars.
                    while (newCharIndex < spaceUsed) {
                        if (Character.isHighSurrogate(mText[newCharIndex])) {
                            if (WcWidth.width(Character.toCodePoint(mText[newCharIndex], mText[newCharIndex + 1])) <= 0) newCharIndex += 2
                            else break
                        } else if (WcWidth.width(mText[newCharIndex].code) <= 0) {
                            newCharIndex++
                        } else {
                            break
                        }
                    }
                    return newCharIndex
                } else if (currentColumn > column) {
                    // A wide character goes past the column.
                    return currentCharIndex
                }
            }
            currentCharIndex = newCharIndex
        }
    }

    private fun wideDisplayCharacterStartingAt(column: Int): Boolean {
        var currentCharIndex = 0
        var currentColumn = 0
        while (currentCharIndex < spaceUsed) {
            val c = mText[currentCharIndex++]
            val codePoint = if (Character.isHighSurrogate(c)) Character.toCodePoint(c, mText[currentCharIndex++]) else c.code
            val wcwidth = WcWidth.width(codePoint)
            if (wcwidth > 0) {
                if (currentColumn == column && wcwidth == 2) return true
                currentColumn += wcwidth
                if (currentColumn > column) return false
            }
        }
        return false
    }

    /** Fills the row with spaces in the style. */
    fun clear(style: Long) {
        mText.fill(' ')
        mStyle.fill(style)
        spaceUsed = mColumns
        mHasNonOneWidthOrSurrogateChars = false
    }

    // https://github.com/steven676/Android-Terminal-Emulator/commit/9a47042620bec87617f0b4f5d50568535668fe26
    fun setChar(column: Int, codePoint: Int, style: Long) {
        var columnToSet = column
        require(columnToSet >= 0 && columnToSet < mStyle.size) { "TerminalRow.setChar(): columnToSet=$columnToSet, codePoint=$codePoint, style=$style" }

        mStyle[columnToSet] = style
        val newCodePointDisplayWidth = WcWidth.width(codePoint)

        // The fast path: no char with a width other than 1.
        if (!mHasNonOneWidthOrSurrogateChars) {
            if (codePoint >= Character.MIN_SUPPLEMENTARY_CODE_POINT || newCodePointDisplayWidth != 1) {
                mHasNonOneWidthOrSurrogateChars = true
            } else {
                mText[columnToSet] = codePoint.toChar()
                return
            }
        }

        val newIsCombining = newCodePointDisplayWidth <= 0
        val wasExtraColForWideChar = columnToSet > 0 && wideDisplayCharacterStartingAt(columnToSet - 1)

        if (newIsCombining) {
            // A combining char on the second half of a wide character goes to the wide character.
            if (wasExtraColForWideChar) columnToSet--
        } else {
            // Overwrite of the second half of a wide character that starts in the column before.
            if (wasExtraColForWideChar) setChar(columnToSet - 1, ' '.code, style)
            // Overwrite of the first half of a wide character that starts in the next column.
            if (newCodePointDisplayWidth == 2 && wideDisplayCharacterStartingAt(columnToSet + 1)) setChar(columnToSet + 1, ' '.code, style)
        }

        var text = mText
        val oldStartOfColumnIndex = findStartOfColumn(columnToSet)
        val oldCodePointDisplayWidth = WcWidth.width(text, oldStartOfColumnIndex)

        // The number of chars of mText that the column uses now.
        val oldCharactersUsedForColumn = if (columnToSet + oldCodePointDisplayWidth < mColumns) {
            findStartOfColumn(columnToSet + oldCodePointDisplayWidth) - oldStartOfColumnIndex
        } else {
            spaceUsed - oldStartOfColumnIndex
        }

        // A column keeps at most MAX_COMBINING_CHARACTERS_PER_COLUMN combining chars. Ignore more.
        if (newIsCombining) {
            val count = WcWidth.zeroWidthCharsCount(mText, oldStartOfColumnIndex, oldStartOfColumnIndex + oldCharactersUsedForColumn)
            if (count >= MAX_COMBINING_CHARACTERS_PER_COLUMN) return
        }

        // A combining char adds to the column. Any other char replaces it.
        // FIXME: an unassigned character also gets width 0.
        var newCharactersUsedForColumn = Character.charCount(codePoint)
        if (newIsCombining) newCharactersUsedForColumn += oldCharactersUsedForColumn

        val oldNextColumnIndex = oldStartOfColumnIndex + oldCharactersUsedForColumn
        val newNextColumnIndex = oldStartOfColumnIndex + newCharactersUsedForColumn

        val javaCharDifference = newCharactersUsedForColumn - oldCharactersUsedForColumn
        if (javaCharDifference > 0) {
            // Move the rest of the line right.
            val oldCharactersAfterColumn = spaceUsed - oldNextColumnIndex
            if (spaceUsed + javaCharDifference > text.size) {
                val newText = CharArray(text.size + mColumns)
                System.arraycopy(text, 0, newText, 0, oldNextColumnIndex)
                System.arraycopy(text, oldNextColumnIndex, newText, newNextColumnIndex, oldCharactersAfterColumn)
                text = newText
                mText = newText
            } else {
                System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, oldCharactersAfterColumn)
            }
        } else if (javaCharDifference < 0) {
            // Move the rest of the line left.
            System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, spaceUsed - oldNextColumnIndex)
        }
        spaceUsed += javaCharDifference

        // A combining char goes after the current contents of the column, so that it changes them.
        Character.toChars(codePoint, text, oldStartOfColumnIndex + if (newIsCombining) oldCharactersUsedForColumn else 0)

        if (oldCodePointDisplayWidth == 2 && newCodePointDisplayWidth == 1) {
            // The second half of the old wide character becomes a space: add one char.
            if (spaceUsed + 1 > text.size) {
                val newText = CharArray(text.size + mColumns)
                System.arraycopy(text, 0, newText, 0, newNextColumnIndex)
                System.arraycopy(text, newNextColumnIndex, newText, newNextColumnIndex + 1, spaceUsed - newNextColumnIndex)
                text = newText
                mText = newText
            } else {
                System.arraycopy(text, newNextColumnIndex, text, newNextColumnIndex + 1, spaceUsed - newNextColumnIndex)
            }
            text[newNextColumnIndex] = ' '
            ++spaceUsed
        } else if (oldCodePointDisplayWidth == 1 && newCodePointDisplayWidth == 2) {
            when (columnToSet) {
                mColumns - 1 -> throw IllegalArgumentException("Cannot put wide character in last column")
                // Cut the line after the second half of the wide character.
                mColumns - 2 -> spaceUsed = newNextColumnIndex
                else -> {
                    // The wide character covers the next column: remove its chars. The check at the start
                    // of this function makes sure that it is not a wide character.
                    val newNextNextColumnIndex = newNextColumnIndex + if (Character.isHighSurrogate(mText[newNextColumnIndex])) 2 else 1
                    val nextLen = newNextNextColumnIndex - newNextColumnIndex
                    System.arraycopy(text, newNextNextColumnIndex, text, newNextColumnIndex, spaceUsed - newNextNextColumnIndex)
                    spaceUsed -= nextLen
                }
            }
        }
    }

    /** True if the row has only spaces. */
    fun isBlank(): Boolean {
        for (i in 0 until spaceUsed) if (mText[i] != ' ') return false
        return true
    }

    fun getStyle(column: Int): Long = mStyle[column]

    private companion object {
        const val SPARE_CAPACITY_FACTOR = 1.5f

        /**
         * The most combining chars in one column, after the base character. More are ignored.
         * Unicode sets no limit, and UAX 15 Stream-Safe Text Format allows 30. Real text uses fewer than 10.
         * 15 is enough for terminal programs, keeps a row small, and stops a hostile program from slowing the terminal.
         */
        const val MAX_COMBINING_CHARACTERS_PER_COLUMN = 15
    }
}
