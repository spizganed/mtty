package com.termux.terminal

import android.util.Base64
import java.util.Locale

/**
 * Parses the bytes of a program and writes the text into a screen. Holds all the terminal state.
 * Emulates a subset of xterm, which emulates a subset of the DEC vt100.
 *
 * References:
 * - https://invisible-island.net/xterm/ctlseqs/ctlseqs.html
 * - https://en.wikipedia.org/wiki/ANSI_escape_code
 * - https://man.he.net/man4/console_codes
 * - https://www.vt100.net/docs/vt510-rm/chapter4
 * - https://en.wikipedia.org/wiki/ISO/IEC_2022 (7-bit and 8-bit GL and GR)
 * - http://bjh21.me.uk/all-escapes/all-escapes.txt
 */
class TerminalEmulator(
    private val mSession: TerminalOutput,
    columns: Int,
    rows: Int,
    private var mCellWidthPixels: Int,
    private var mCellHeightPixels: Int,
    transcriptRows: Int?,
    private val mClient: TerminalSessionClient?,
) {
    /** The number of rows and columns of the screen. */
    @JvmField var mRows = rows
    @JvmField var mColumns = columns

    /** The normal screen. It keeps the scroll history. */
    private val mMainBuffer = TerminalBuffer(columns, getTerminalTranscriptRows(transcriptRows), rows)

    /**
     * The alternate screen: the size of the display, with no history.
     * See https://invisible-island.net/xterm/ctlseqs/ctlseqs.html#h2-The-Alternate-Screen-Buffer
     */
    @JvmField val mAltBuffer = TerminalBuffer(columns, rows, rows)

    /** The current screen: [mMainBuffer] or [mAltBuffer]. */
    var screen: TerminalBuffer = mMainBuffer
        private set

    var title: String? = null
        private set(newTitle) {
            val oldTitle = field
            field = newTitle
            if (oldTitle != newTitle) mSession.titleChanged(oldTitle, newTitle)
        }
    private val mTitleStack = ArrayList<String?>()

    /** The cursor position, from (0, 0) to (mRows - 1, mColumns - 1). */
    var cursorRow = 0
        private set
    var cursorCol = 0
        private set

    /** One of the TERMINAL_CURSOR_STYLE_* values. */
    var cursorStyle = DEFAULT_TERMINAL_CURSOR_STYLE
        private set

    /** The index of the current argument of the escape sequence, 0 to MAX_ESCAPE_PARAMETERS - 1. */
    private var mArgIndex = 0

    /** The arguments of the escape sequence. */
    private val mArgs = IntArray(MAX_ESCAPE_PARAMETERS)

    /** Bit N is set if mArgs[N] is a sub-parameter (it comes after a colon). */
    private var mArgsSubParamsBitSet = 0

    /** The text arguments of an OSC or DCS sequence. */
    private val mOSCOrDeviceControlArgs = StringBuilder()

    /** While one char is parsed: true if the escape sequence continues, false if it ends. */
    private var mContinueSequence = false

    /** The state of the escape sequence parser: one of the ESC_* values. */
    private var mEscapeState = 0

    private val mSavedStateMain = SavedScreenState()
    private val mSavedStateAlt = SavedScreenState()

    /** https://vt100.net/docs/vt102-ug/table5-15.html */
    private var mUseLineDrawingG0 = false
    private var mUseLineDrawingG1 = false
    private var mUseLineDrawingUsesG0 = true

    /** See [mapDecSetBitToInternalBit]. */
    private var mCurrentDecSetFlags = 0
    private var mSavedDecSetFlags = 0

    /** Insert mode: a new char pushes the text to the right. Chars past the right margin are lost. */
    private var mInsertMode = false

    /** mTabStop[i] is true if column i has a tab stop. */
    private var mTabStop = BooleanArray(columns)

    /**
     * The top margin of the scroll region: 0 to mRows - 2. The bottom margin: mTopMargin + 2 to mRows,
     * the first row below the region. The left and right margins: 0 to mColumns.
     */
    private var mTopMargin = 0
    private var mBottomMargin = 0
    private var mLeftMargin = 0
    private var mRightMargin = 0

    /**
     * True if the next char wraps to the next line. On the last column a char goes into that column, the cursor
     * stays, and this flag is set. The next char then goes to the next line.
     */
    private var mAboutToAutoWrap = false

    /** True if the cursor blinks. The cursor must also be on (DECSET 25). */
    var cursorBlinkingEnabled = false

    /** The blink phase of the cursor: true is visible. */
    var cursorBlinkState = false

    /**
     * The current foreground, background and underline colors: a color index (0 to 258) or a 24-bit color
     * with the top byte 0xff. The underline color is parsed but not drawn yet. See [TextStyle].
     */
    @JvmField var mForeColor = 0
    @JvmField var mBackColor = 0
    @JvmField var mUnderlineColor = 0

    /** The current [TextStyle] effect bits. */
    @JvmField var mEffect = 0

    /** The number of rows that scrolled since [clearScrollCounter]. The selection moves up with the text. */
    var scrollCounter = 0
        private set

    private var mUtf8ToFollow = 0
    private var mUtf8Index = 0
    private val mUtf8InputBuffer = ByteArray(4)
    private var mLastEmittedCodePoint = -1

    @JvmField val mColors = TerminalColors()

    init { reset() }

    private fun isDecsetInternalBitSet(bit: Int) = mCurrentDecSetFlags and bit != 0

    private fun setDecsetinternalBit(internalBit: Int, set: Boolean) {
        if (set) {
            // Only one mouse mode at a time.
            if (internalBit == DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE) {
                setDecsetinternalBit(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT, false)
            } else if (internalBit == DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT) {
                setDecsetinternalBit(DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE, false)
            }
            mCurrentDecSetFlags = mCurrentDecSetFlags or internalBit
        } else {
            mCurrentDecSetFlags = mCurrentDecSetFlags and internalBit.inv()
        }
    }

    val isAlternateBufferActive: Boolean
        get() = screen === mAltBuffer

    /** True when the program asked for focus in and out events (DECSET 1004). */
    fun isSendFocusEvents() = isDecsetInternalBitSet(DECSET_BIT_SEND_FOCUS_EVENTS)

    private fun getTerminalTranscriptRows(transcriptRows: Int?): Int =
        if (transcriptRows == null || transcriptRows < TERMINAL_TRANSCRIPT_ROWS_MIN || transcriptRows > TERMINAL_TRANSCRIPT_ROWS_MAX) {
            DEFAULT_TERMINAL_TRANSCRIPT_ROWS
        } else {
            transcriptRows
        }

    /** Sends a mouse event to the program. mouseButton is one of the MOUSE_* values. */
    fun sendMouseEvent(mouseButton: Int, column: Int, row: Int, pressed: Boolean) {
        val col = column.coerceIn(1, mColumns)
        val r = row.coerceIn(1, mRows)
        if (mouseButton == MOUSE_LEFT_BUTTON_MOVED && !isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT)) {
            // No motion events in this mode.
        } else if (isDecsetInternalBitSet(DECSET_BIT_MOUSE_PROTOCOL_SGR)) {
            mSession.write(String.format("\u001b[<%d;%d;%d" + (if (pressed) 'M' else 'm'), mouseButton, col, r))
        } else {
            // 3 is the release of all buttons. The old protocol has one byte for each value: skip a far position.
            val button = if (pressed) mouseButton else 3
            if (col <= 255 - 32 && r <= 255 - 32) {
                val data = byteArrayOf(27, '['.code.toByte(), 'M'.code.toByte(), (32 + button).toByte(), (32 + col).toByte(), (32 + r).toByte())
                mSession.write(data, 0, data.size)
            }
        }
    }

    fun resize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        mCellWidthPixels = cellWidthPixels
        mCellHeightPixels = cellHeightPixels

        if (mRows == rows && mColumns == columns) return
        require(columns >= 2 && rows >= 2) { "rows=$rows, columns=$columns" }

        if (mRows != rows) {
            mRows = rows
            mTopMargin = 0
            mBottomMargin = mRows
        }
        if (mColumns != columns) {
            val oldColumns = mColumns
            mColumns = columns
            val oldTabStop = mTabStop
            mTabStop = BooleanArray(mColumns)
            setDefaultTabStops()
            oldTabStop.copyInto(mTabStop, 0, 0, minOf(oldColumns, columns))
            mLeftMargin = 0
            mRightMargin = mColumns
        }
        resizeScreen()
    }

    private fun resizeScreen() {
        val cursor = intArrayOf(cursorCol, cursorRow)
        val newTotalRows = if (screen === mAltBuffer) mRows else mMainBuffer.mTotalRows
        screen.resize(mColumns, mRows, newTotalRows, cursor, style, isAlternateBufferActive)
        cursorCol = cursor[0]
        cursorRow = cursor[1]
    }

    /** Takes the cursor style from the client, or the default. */
    private fun setCursorStyle() {
        val s = mClient?.getTerminalCursorStyle()
        cursorStyle = if (s == null || s !in TERMINAL_CURSOR_STYLES_LIST) DEFAULT_TERMINAL_CURSOR_STYLE else s
    }

    fun isReverseVideo() = isDecsetInternalBitSet(DECSET_BIT_REVERSE_VIDEO)

    fun isCursorEnabled() = isDecsetInternalBitSet(DECSET_BIT_CURSOR_ENABLED)

    fun shouldCursorBeVisible() = isCursorEnabled() && (!cursorBlinkingEnabled || cursorBlinkState)

    fun isKeypadApplicationMode() = isDecsetInternalBitSet(DECSET_BIT_APPLICATION_KEYPAD)

    fun isCursorKeysApplicationMode() = isDecsetInternalBitSet(DECSET_BIT_APPLICATION_CURSOR_KEYS)

    /** True if mouse events go to the program as escape sequences. */
    fun isMouseTrackingActive() =
        isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE) || isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT)

    private fun setDefaultTabStops() {
        for (i in 0 until mColumns) mTabStop[i] = (i and 7) == 0 && i != 0
    }

    /** Parses the first length bytes of the buffer (normally the output of the program). */
    fun append(buffer: ByteArray, length: Int) {
        for (i in 0 until length) processByte(buffer[i])
    }

    private fun processByte(byteToProcess: Byte) {
        val b = byteToProcess.toInt()
        if (mUtf8ToFollow > 0) {
            if (b and 0xC0 == 0x80) {
                // 10xxxxxx: a continuation byte.
                mUtf8InputBuffer[mUtf8Index++] = byteToProcess
                if (--mUtf8ToFollow == 0) {
                    val firstByteMask = if (mUtf8Index == 2) 0x1F else if (mUtf8Index == 3) 0x0F else 0x07
                    var codePoint = mUtf8InputBuffer[0].toInt() and firstByteMask
                    for (i in 1 until mUtf8Index) codePoint = (codePoint shl 6) or (mUtf8InputBuffer[i].toInt() and 0x3F)
                    if ((codePoint <= 0x7F && mUtf8Index > 1) || (codePoint < 0x7FF && mUtf8Index > 2) || (codePoint < 0xFFFF && mUtf8Index > 3)) {
                        // An overlong encoding.
                        codePoint = UNICODE_REPLACEMENT_CHAR
                    }

                    mUtf8Index = 0
                    mUtf8ToFollow = 0

                    if (codePoint in 0x80..0x9F) {
                        // A C1 control char from UTF-8: ignore it. Nothing uses them now, and binary output can
                        // break the terminal state with them. xterm does not allow them in UTF-8 either.
                    } else {
                        val type = Character.getType(codePoint)
                        if (type == Character.UNASSIGNED.toInt() || type == Character.SURROGATE.toInt()) codePoint = UNICODE_REPLACEMENT_CHAR
                        processCodePoint(codePoint)
                    }
                }
            } else {
                // Not a continuation byte: the sequence so far becomes one replacement char. Unicode 6.2, chapter 3:
                // a converter must not use the bad byte as part of the bad sequence if it can start a good one.
                mUtf8Index = 0
                mUtf8ToFollow = 0
                emitCodePoint(UNICODE_REPLACEMENT_CHAR)
                processByte(byteToProcess)
            }
        } else {
            when {
                b and 0x80 == 0 -> { processCodePoint(b); return } // 7-bit ASCII.
                b and 0xE0 == 0xC0 -> mUtf8ToFollow = 1 // 110xxxxx: 2 bytes.
                b and 0xF0 == 0xE0 -> mUtf8ToFollow = 2 // 1110xxxx: 3 bytes.
                b and 0xF8 == 0xF0 -> mUtf8ToFollow = 3 // 11110xxx: 4 bytes.
                else -> { processCodePoint(UNICODE_REPLACEMENT_CHAR); return } // Not a valid first byte.
            }
            mUtf8InputBuffer[mUtf8Index++] = byteToProcess
        }
    }

    private fun processCodePoint(b: Int) {
        // An APC string can hold any chars, so it goes first.
        if (mEscapeState == ESC_APC) {
            doApc(b)
            return
        } else if (mEscapeState == ESC_APC_ESCAPE) {
            doApcEscape(b)
            return
        }

        when (b) {
            0 -> {} // NUL: nothing.
            7 -> if (mEscapeState == ESC_OSC) doOsc(b) else mSession.onBell() // BEL ends an OSC string, else rings.
            8 -> { // BS
                if (mLeftMargin == cursorCol) {
                    // Go back to the end of the previous row if the text wrapped there.
                    val previousRow = cursorRow - 1
                    if (previousRow >= 0 && screen.getLineWrap(previousRow)) {
                        screen.clearLineWrap(previousRow)
                        setCursorRowCol(previousRow, mRightMargin - 1)
                    }
                } else {
                    setCursorCol(cursorCol - 1)
                }
            }
            // HT: move to the next tab stop, not past the edge. xterm does not color the cells it skips.
            9 -> cursorCol = nextTabStop(1)
            10, 11, 12 -> doLinefeed() // LF, VT, FF.
            13 -> setCursorCol(mLeftMargin) // CR
            14 -> mUseLineDrawingUsesG0 = false // SO: use the G1 char set.
            15 -> mUseLineDrawingUsesG0 = true // SI: use the G0 char set.
            24, 26 -> { // CAN, SUB.
                if (mEscapeState != ESC_NONE) {
                    // FIXME: what is this for?
                    mEscapeState = ESC_NONE
                    emitCodePoint(127)
                }
            }
            27 -> { // ESC
                // Ignore ESC in a DCS string: it can be the start of the string terminator.
                if (mEscapeState == ESC_P) return
                if (mEscapeState != ESC_OSC) startEscapeSequence() else doOsc(b)
            }
            else -> {
                mContinueSequence = false
                when (mEscapeState) {
                    ESC_NONE -> if (b >= 32) emitCodePoint(b)
                    ESC -> doEsc(b)
                    ESC_POUND -> doEscPound(b)
                    ESC_SELECT_LEFT_PAREN -> mUseLineDrawingG0 = b == '0'.code // Designate the G0 char set.
                    ESC_SELECT_RIGHT_PAREN -> mUseLineDrawingG1 = b == '0'.code // Designate the G1 char set.
                    ESC_CSI -> doCsi(b)
                    ESC_CSI_UNSUPPORTED_PARAMETER_BYTE, ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE -> doCsiUnsupportedParameterOrIntermediateByte(b)
                    // Soft terminal reset (DECSTR).
                    ESC_CSI_EXCLAMATION -> if (b == 'p'.code) reset() else unknownSequence(b)
                    ESC_CSI_QUESTIONMARK -> doCsiQuestionMark(b)
                    ESC_CSI_BIGGERTHAN -> doCsiBiggerThan(b)
                    ESC_CSI_DOLLAR -> doCsiDollar(b)
                    ESC_CSI_DOUBLE_QUOTE -> {
                        if (b == 'q'.code) {
                            // DECSCA: https://vt100.net/docs/vt510-rm/DECSCA
                            when (getArg0(0)) {
                                0, 2 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_PROTECTED.inv() // DECSED and DECSEL can erase.
                                1 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_PROTECTED // DECSED and DECSEL cannot erase.
                                else -> unknownSequence(b)
                            }
                        } else {
                            unknownSequence(b)
                        }
                    }
                    ESC_CSI_SINGLE_QUOTE -> {
                        if (b == '}'.code) { // DECIC: insert columns (default 1). VT420 and up.
                            val columnsAfterCursor = mRightMargin - cursorCol
                            val columnsToInsert = minOf(getArg0(1), columnsAfterCursor)
                            val columnsToMove = columnsAfterCursor - columnsToInsert
                            screen.blockCopy(cursorCol, 0, columnsToMove, mRows, cursorCol + columnsToInsert, 0)
                            blockClear(cursorCol, 0, columnsToInsert, mRows)
                        } else if (b == '~'.code) { // DECDC: delete columns (default 1). VT420 and up.
                            val columnsAfterCursor = mRightMargin - cursorCol
                            val columnsToDelete = minOf(getArg0(1), columnsAfterCursor)
                            val columnsToMove = columnsAfterCursor - columnsToDelete
                            screen.blockCopy(cursorCol + columnsToDelete, 0, columnsToMove, mRows, cursorCol, 0)
                        } else {
                            unknownSequence(b)
                        }
                    }
                    ESC_PERCENT -> {}
                    ESC_OSC -> doOsc(b)
                    ESC_OSC_ESC -> doOscEsc(b)
                    ESC_P -> doDeviceControl(b)
                    ESC_CSI_QUESTIONMARK_ARG_DOLLAR -> {
                        if (b == 'p'.code) {
                            // DECRQM: report a DEC private mode. 1 set, 2 reset, 0 not known.
                            val mode = getArg0(0)
                            val value = if (mode == 47 || mode == 1047 || mode == 1049) {
                                // The screen field holds this state.
                                if (screen === mAltBuffer) 1 else 2
                            } else {
                                val internalBit = mapDecSetBitToInternalBit(mode)
                                if (internalBit != -1) {
                                    if (isDecsetInternalBitSet(internalBit)) 1 else 2
                                } else {
                                    Logger.logError(mClient, LOG_TAG, "Got DECRQM for unrecognized private DEC mode=$mode")
                                    0
                                }
                            }
                            mSession.write(String.format(Locale.US, "\u001b[?%d;%d\$y", mode, value))
                        } else {
                            unknownSequence(b)
                        }
                    }
                    ESC_CSI_ARGS_SPACE -> {
                        val arg = getArg0(0)
                        when (b) {
                            // DECSCUSR: the cursor style. Blink and steady are the same here.
                            'q'.code -> when (arg) {
                                0, 1, 2 -> cursorStyle = TERMINAL_CURSOR_STYLE_BLOCK
                                3, 4 -> cursorStyle = TERMINAL_CURSOR_STYLE_UNDERLINE
                                5, 6 -> cursorStyle = TERMINAL_CURSOR_STYLE_BAR
                            }
                            't'.code, 'u'.code -> {} // The margin bell volume: ignore.
                            else -> unknownSequence(b)
                        }
                    }
                    ESC_CSI_ARGS_ASTERIX -> {
                        val attributeChangeExtent = getArg0(0)
                        if (b == 'x'.code && attributeChangeExtent in 0..2) {
                            // DECSACE: https://vt100.net/docs/vt510-rm/DECSACE
                            setDecsetinternalBit(DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE, attributeChangeExtent == 2)
                        } else {
                            unknownSequence(b)
                        }
                    }
                    else -> unknownSequence(b)
                }
                if (!mContinueSequence) mEscapeState = ESC_NONE
            }
        }
    }

    /** CSI ... $ : the rectangular area functions. */
    private fun doCsiDollar(b: Int) {
        val originMode = isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE)
        val effectiveTopMargin = if (originMode) mTopMargin else 0
        val effectiveBottomMargin = if (originMode) mBottomMargin else mRows
        val effectiveLeftMargin = if (originMode) mLeftMargin else 0
        val effectiveRightMargin = if (originMode) mRightMargin else mColumns
        when (b) {
            'v'.code -> {
                // DECCRA: copy a rectangular area (https://vt100.net/docs/vt510-rm/DECCRA). Origin mode moves the
                // area. A value past the page is the page size. The part of the destination off the page is cut.
                // The cursor does not move.
                val topSource = minOf(getArg(0, 1, true) - 1 + effectiveTopMargin, mRows)
                val leftSource = minOf(getArg(1, 1, true) - 1 + effectiveLeftMargin, mColumns)
                // Bottom and right are inclusive: do not subtract 1.
                val bottomSource = minOf(maxOf(getArg(2, mRows, true) + effectiveTopMargin, topSource), mRows)
                val rightSource = minOf(maxOf(getArg(3, mColumns, true) + effectiveLeftMargin, leftSource), mColumns)
                // Argument 4 is the source page, 7 the destination page.
                val destinationTop = minOf(getArg(5, 1, true) - 1 + effectiveTopMargin, mRows)
                val destinationLeft = minOf(getArg(6, 1, true) - 1 + effectiveLeftMargin, mColumns)
                val heightToCopy = minOf(mRows - destinationTop, bottomSource - topSource)
                val widthToCopy = minOf(mColumns - destinationLeft, rightSource - leftSource)
                screen.blockCopy(leftSource, topSource, widthToCopy, heightToCopy, destinationLeft, destinationTop)
            }
            // DECSERA ({): selective erase. DECFRA (x): fill. DECERA (z): erase. All on a rectangular area.
            '{'.code, 'x'.code, 'z'.code -> {
                val erase = b != 'x'.code
                val selective = b == '{'.code
                // Only DECSERA keeps the visual attributes.
                val keepVisualAttributes = erase && selective
                var argIndex = 0
                val fillChar = if (erase) ' '.code else getArg(argIndex++, -1, true)
                // DECFRA ignores a fill char outside 32 to 126 and 160 to 255.
                if (fillChar in 32..126 || fillChar in 160..255) {
                    // A value past the page is the page size.
                    val top = minOf(getArg(argIndex++, 1, true) + effectiveTopMargin, effectiveBottomMargin + 1)
                    val left = minOf(getArg(argIndex++, 1, true) + effectiveLeftMargin, effectiveRightMargin + 1)
                    val bottom = minOf(getArg(argIndex++, mRows, true) + effectiveTopMargin, effectiveBottomMargin)
                    val right = minOf(getArg(argIndex, mColumns, true) + effectiveLeftMargin, effectiveRightMargin)
                    val style = style
                    for (row in top - 1 until bottom) {
                        for (col in left - 1 until right) {
                            if (!selective || TextStyle.decodeEffect(screen.getStyleAt(row, col)) and TextStyle.CHARACTER_ATTRIBUTE_PROTECTED == 0) {
                                screen.setChar(col, row, fillChar, if (keepVisualAttributes) screen.getStyleAt(row, col) else style)
                            }
                        }
                    }
                }
            }
            // DECCARA (r): change the attributes of a rectangular area. DECRARA (t): reverse them.
            'r'.code, 't'.code -> {
                val reverse = b == 't'.code
                // FIXME: origin mode must move the area.
                val top = minOf(getArg(0, 1, true) - 1, effectiveBottomMargin) + effectiveTopMargin
                val left = minOf(getArg(1, 1, true) - 1, effectiveRightMargin) + effectiveLeftMargin
                val bottom = minOf(getArg(2, mRows, true) + 1, effectiveBottomMargin - 1) + effectiveTopMargin
                val right = minOf(getArg(3, mColumns, true) + 1, effectiveRightMargin - 1) + effectiveLeftMargin
                if (mArgIndex >= 4) {
                    if (mArgIndex >= mArgs.size) mArgIndex = mArgs.size - 1
                    for (i in 4..mArgIndex) {
                        var bits = 0
                        var setOrClear = true
                        when (getArg(i, 0, false)) {
                            0 -> { // No bold, no underline, no blink, positive image.
                                bits = TextStyle.CHARACTER_ATTRIBUTE_BOLD or TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE or
                                    TextStyle.CHARACTER_ATTRIBUTE_BLINK or TextStyle.CHARACTER_ATTRIBUTE_INVERSE
                                if (!reverse) setOrClear = false
                            }
                            1 -> bits = TextStyle.CHARACTER_ATTRIBUTE_BOLD
                            4 -> bits = TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE
                            5 -> bits = TextStyle.CHARACTER_ATTRIBUTE_BLINK
                            7 -> bits = TextStyle.CHARACTER_ATTRIBUTE_INVERSE
                            22 -> { bits = TextStyle.CHARACTER_ATTRIBUTE_BOLD; setOrClear = false }
                            24 -> { bits = TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE; setOrClear = false }
                            25 -> { bits = TextStyle.CHARACTER_ATTRIBUTE_BLINK; setOrClear = false }
                            27 -> { bits = TextStyle.CHARACTER_ATTRIBUTE_INVERSE; setOrClear = false }
                        }
                        // DECRARA uses only 1, 4, 5 and 7.
                        if (!reverse || setOrClear) {
                            screen.setOrClearEffect(
                                bits, setOrClear, reverse, isDecsetInternalBitSet(DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE),
                                effectiveLeftMargin, effectiveRightMargin, top, left, bottom, right,
                            )
                        }
                    }
                }
            }
            else -> unknownSequence(b)
        }
    }

    /** In a DCS string (ESC P). */
    private fun doDeviceControl(b: Int) {
        if (b == '\\'.code) {
            // ESC \ ends the string.
            val dcs = mOSCOrDeviceControlArgs.toString()
            if (dcs.startsWith("\$q")) {
                // DECRQSS: request a status string.
                if (dcs == "\$q\"p") {
                    // DECSCL, the conformance level: https://vt100.net/docs/vt510-rm/DECSCL
                    mSession.write("\u001bP1\$r64;1\"p\u001b\\")
                } else {
                    finishSequenceAndLogError("Unrecognized DECRQSS string: '$dcs'")
                }
            } else if (dcs.startsWith("+q")) {
                // XTGETTCAP: a list of termcap or terminfo names, hex encoded (2 digits per char), split by ';'.
                // "Co" or "colors" is the color count, "TN" or "name" the terminal name. xterm replies
                // DCS 1 + r name = value ST (the value hex encoded) for a known name, DCS 0 + r name ST for others.
                // Example: "ESC P + q 6b75 ESC \" asks for ku (cursor up). The reply in normal cursor mode is
                // "ESC P 1 + r 6b75 = 1B5B41 ESC \" (ESC [ A).
                for (part in dcs.substring(2).split(";")) {
                    if (part.length % 2 == 0) {
                        val transBuffer = StringBuilder()
                        var i = 0
                        while (i < part.length) {
                            try {
                                transBuffer.append(java.lang.Long.decode("0x" + part[i] + part[i + 1]).toInt().toChar())
                            } catch (e: NumberFormatException) {
                                Logger.logStackTraceWithMessage(mClient, LOG_TAG, "Invalid device termcap/terminfo encoded name \"$part\"", e)
                            }
                            i += 2
                        }

                        val trans = transBuffer.toString()
                        val responseValue = when (trans) {
                            "Co", "colors" -> "256"
                            "TN", "name" -> "xterm"
                            else -> KeyHandler.getCodeFromTermcap(
                                trans, isDecsetInternalBitSet(DECSET_BIT_APPLICATION_CURSOR_KEYS), isDecsetInternalBitSet(DECSET_BIT_APPLICATION_KEYPAD),
                            )
                        }
                        if (responseValue == null) {
                            // %1 is the Help key, &8 the Undo key: ignore them.
                            if (trans != "%1" && trans != "&8") Logger.logWarn(mClient, LOG_TAG, "Unhandled termcap/terminfo name: '$trans'")
                            mSession.write("\u001bP0+r$part\u001b\\")
                        } else {
                            val hexEncoded = StringBuilder()
                            for (c in responseValue) hexEncoded.append(String.format("%02X", c.code))
                            mSession.write("\u001bP1+r$part=$hexEncoded\u001b\\")
                        }
                    } else {
                        Logger.logError(mClient, LOG_TAG, "Invalid device termcap/terminfo name of odd length: $part")
                    }
                }
            } else {
                if (LOG_ESCAPE_SEQUENCES) Logger.logError(mClient, LOG_TAG, "Unrecognized device control string: $dcs")
            }
            finishSequence()
        } else {
            if (mOSCOrDeviceControlArgs.length > MAX_OSC_STRING_LENGTH) {
                // Too long.
                mOSCOrDeviceControlArgs.setLength(0)
                finishSequence()
            } else {
                mOSCOrDeviceControlArgs.appendCodePoint(b)
                continueSequence(mEscapeState)
            }
        }
    }

    /** In an APC string (ESC _). The terminal ignores APC strings. */
    private fun doApc(b: Int) {
        if (b == 27) continueSequence(ESC_APC_ESCAPE)
    }

    /** After an ESC in an APC string. */
    private fun doApcEscape(b: Int) {
        // ESC \ ends the string. Any other char after ESC is part of the string.
        if (b == '\\'.code) finishSequence() else continueSequence(ESC_APC)
    }

    private fun nextTabStop(numTabs: Int): Int {
        var n = numTabs
        for (i in cursorCol + 1 until mColumns) if (mTabStop[i] && --n == 0) return minOf(i, mRightMargin)
        return mRightMargin - 1
    }

    /**
     * In ESC_CSI_UNSUPPORTED_PARAMETER_BYTE or ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE: parse the rest of the
     * sequence and ignore it. A CSI sequence has parameter bytes (0x30 to 0x3F), then intermediate bytes
     * (0x20 to 0x2F), then one final byte (0x40 to 0x7E).
     * See https://en.wikipedia.org/wiki/ANSI_escape_code#Control_Sequence_Introducer_commands
     */
    private fun doCsiUnsupportedParameterOrIntermediateByte(b: Int) {
        if (mEscapeState == ESC_CSI_UNSUPPORTED_PARAMETER_BYTE && b in 0x30..0x3F) {
            continueSequence(ESC_CSI_UNSUPPORTED_PARAMETER_BYTE)
        } else if (b in 0x20..0x2F) {
            continueSequence(ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE)
        } else if (b in 0x40..0x7E) {
            // The final byte. unknownSequence() would log only the final byte, so end without a log.
            finishSequence()
        } else {
            unknownSequence(b)
        }
    }

    /** After CSI ?. */
    private fun doCsiQuestionMark(b: Int) {
        when (b) {
            // DECSED (J): selective erase in the display. DECSEL (K): in the line.
            'J'.code, 'K'.code -> {
                mAboutToAutoWrap = false
                val fillChar = ' '.code
                var startCol = -1
                var startRow = -1
                var endCol = -1
                var endRow = -1
                val justRow = b == 'K'.code
                when (getArg0(0)) {
                    0 -> { // From the cursor to the end, inclusive (default).
                        startCol = cursorCol
                        startRow = cursorRow
                        endCol = mColumns
                        endRow = if (justRow) cursorRow + 1 else mRows
                    }
                    1 -> { // From the start to the cursor, inclusive.
                        startCol = 0
                        startRow = if (justRow) cursorRow else 0
                        endCol = cursorCol + 1
                        endRow = cursorRow + 1
                    }
                    2 -> { // All of the display or line.
                        startCol = 0
                        startRow = if (justRow) cursorRow else 0
                        endCol = mColumns
                        endRow = if (justRow) cursorRow + 1 else mRows
                    }
                    else -> unknownSequence(b)
                }
                val style = style
                for (row in startRow until endRow) {
                    for (col in startCol until endCol) {
                        if (TextStyle.decodeEffect(screen.getStyleAt(row, col)) and TextStyle.CHARACTER_ATTRIBUTE_PROTECTED == 0) {
                            screen.setChar(col, row, fillChar, style)
                        }
                    }
                }
            }
            'h'.code, 'l'.code -> {
                if (mArgIndex >= mArgs.size) mArgIndex = mArgs.size - 1
                for (i in 0..mArgIndex) doDecSetOrReset(b == 'h'.code, mArgs[i])
            }
            'n'.code -> when (getArg0(-1)) { // DSR, the DEC form.
                // DECXCPR: the cursor position and the page (1). https://vt100.net/docs/vt510-rm/DECXCPR
                6 -> mSession.write(String.format(Locale.US, "\u001b[?%d;%d;1R", cursorRow + 1, cursorCol + 1))
                else -> { finishSequence(); return }
            }
            // Save (s) or restore (r) DEC private modes.
            'r'.code, 's'.code -> {
                if (mArgIndex >= mArgs.size) mArgIndex = mArgs.size - 1
                for (i in 0..mArgIndex) {
                    val externalBit = mArgs[i]
                    val internalBit = mapDecSetBitToInternalBit(externalBit)
                    if (internalBit == -1) {
                        Logger.logWarn(mClient, LOG_TAG, "Ignoring request to save/recall decset bit=$externalBit")
                    } else if (b == 's'.code) {
                        mSavedDecSetFlags = mSavedDecSetFlags or internalBit
                    } else {
                        doDecSetOrReset(mSavedDecSetFlags and internalBit != 0, externalBit)
                    }
                }
            }
            '$'.code -> { continueSequence(ESC_CSI_QUESTIONMARK_ARG_DOLLAR); return }
            else -> parseArg(b)
        }
    }

    private fun doDecSetOrReset(setting: Boolean, externalBit: Int) {
        val internalBit = mapDecSetBitToInternalBit(externalBit)
        if (internalBit != -1) setDecsetinternalBit(internalBit, setting)
        when (externalBit) {
            1 -> {} // DECCKM: application cursor keys.
            3 -> {
                // DECCOLM: 132 or 80 columns. The column count does not change, but the side effects occur.
                // They are important for the "reset" program.
                // FIXME: do this only if DECNCSM (95) is set and the value changes.
                mLeftMargin = 0
                mTopMargin = 0
                mBottomMargin = mRows
                mRightMargin = mColumns
                // DECCOLM turns off DECLRMM, and erases the page.
                setDecsetinternalBit(DECSET_BIT_LEFTRIGHT_MARGIN_MODE, false)
                blockClear(0, 0, mColumns, mRows)
                setCursorRowCol(0, 0)
            }
            4 -> {} // DECSCLM, scroll mode: ignore.
            5 -> {} // Reverse video: the bit is enough.
            6 -> if (setting) setCursorPosition(0, 0) // DECOM: origin mode.
            // 7 autowrap, 8 auto-repeat (DECARM), 9 X10 mouse, 12 cursor blink, 25 cursor visible.
            // All of them tell the client. The renderer reads the cursor state with shouldCursorBeVisible().
            7, 8, 9, 12, 25 -> mClient?.onTerminalCursorStateChange(setting)
            40, 45, 66 -> {} // 80 to 132 mode, reverse wraparound (TODO), DECNKM application keypad.
            69 -> if (!setting) { // DECLRMM: left and right margin mode.
                mLeftMargin = 0
                mRightMargin = mColumns
            }
            // Mouse modes and 1034 (meta sets the eighth bit): the bit is enough or they are ignored.
            1000, 1001, 1002, 1003, 1004, 1005, 1006, 1015, 1034 -> {}
            1048 -> if (setting) saveCursor() else restoreCursor() // Save or restore the cursor as DECSC and DECRC.
            47, 1047, 1049 -> {
                // Set: save the cursor as DECSC and use the alternate screen, cleared.
                // Reset: use the normal screen and restore the cursor as DECRC.
                val newScreen = if (setting) mAltBuffer else mMainBuffer
                if (newScreen !== screen) {
                    val resized = !(newScreen.mColumns == mColumns && newScreen.mScreenRows == mRows)
                    if (setting) saveCursor()
                    screen = newScreen
                    if (!setting) {
                        val col = mSavedStateMain.mSavedCursorCol
                        val row = mSavedStateMain.mSavedCursorRow
                        restoreCursor()
                        if (resized) {
                            // Do not clip the cursor to the current screen: resizeScreen() does that.
                            cursorCol = col
                            cursorRow = row
                        }
                    }
                    if (resized) resizeScreen()
                    if (newScreen === mAltBuffer) newScreen.blockSet(0, 0, mColumns, mRows, ' '.code, style)
                }
            }
            2004 -> {} // Bracketed paste: the bit is enough.
            else -> unknownParameter(externalBit)
        }
    }

    /** After CSI >. */
    private fun doCsiBiggerThan(b: Int) {
        when (b) {
            // DA2, the secondary device attributes. 41 is a VT420. Programs read the second number as the xterm
            // patch level: tmux used it for DECCRA (> 270), vim for XTGETTCAP (> 140) and SGR mouse (> 276).
            // The third number is a keyboard ID that nothing uses now.
            'c'.code -> mSession.write("\u001b[>41;320;0c")
            // XTMODKEYS: set modifyKeyboard (1), modifyCursorKeys (2), modifyFunctionKeys (3) or
            // modifyOtherKeys (4). See https://invisible-island.net/xterm/manpage/xterm.html#RESOURCES
            'm'.code -> Logger.logError(mClient, LOG_TAG, "(ignored) CSI > MODIFY RESOURCE: ${getArg0(-1)} to ${getArg1(-1)}")
            else -> parseArg(b)
        }
    }

    private fun startEscapeSequence() {
        mEscapeState = ESC
        mArgIndex = 0
        mArgs.fill(-1)
        mArgsSubParamsBitSet = 0
    }

    private fun doLinefeed() {
        val belowScrollingRegion = cursorRow >= mBottomMargin
        var newCursorRow = cursorRow + 1
        if (belowScrollingRegion) {
            // Below the scroll region: move down, but do not scroll, until the last row.
            if (cursorRow != mRows - 1) setCursorRow(newCursorRow)
        } else {
            if (newCursorRow == mBottomMargin) {
                scrollDownOneLine()
                newCursorRow = mBottomMargin - 1
            }
            setCursorRow(newCursorRow)
        }
    }

    private fun continueSequence(state: Int) {
        mEscapeState = state
        mContinueSequence = true
    }

    private fun doEscPound(b: Int) {
        // ESC # 8: DECALN, the screen alignment test. Fill the screen with E.
        if (b == '8'.code) screen.blockSet(0, 0, mColumns, mRows, 'E'.code, style) else unknownSequence(b)
    }

    /** After ESC. */
    private fun doEsc(b: Int) {
        when (b) {
            '#'.code -> continueSequence(ESC_POUND)
            '('.code -> continueSequence(ESC_SELECT_LEFT_PAREN)
            ')'.code -> continueSequence(ESC_SELECT_RIGHT_PAREN)
            '6'.code -> { // DECBI, back index: move left, or add a blank column at the left margin.
                if (cursorCol > mLeftMargin) {
                    cursorCol--
                } else {
                    val rows = mBottomMargin - mTopMargin
                    screen.blockCopy(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin - 1, rows, mLeftMargin + 1, mTopMargin)
                    screen.blockSet(mLeftMargin, mTopMargin, 1, rows, ' '.code, TextStyle.encode(mForeColor, mBackColor, 0))
                }
            }
            '7'.code -> saveCursor() // DECSC
            '8'.code -> restoreCursor() // DECRC
            '9'.code -> { // DECFI, forward index: move right, or add a blank column at the right margin.
                if (cursorCol < mRightMargin - 1) {
                    cursorCol++
                } else {
                    val rows = mBottomMargin - mTopMargin
                    screen.blockCopy(mLeftMargin + 1, mTopMargin, mRightMargin - mLeftMargin - 1, rows, mLeftMargin, mTopMargin)
                    screen.blockSet(mRightMargin - 1, mTopMargin, 1, rows, ' '.code, TextStyle.encode(mForeColor, mBackColor, 0))
                }
            }
            'c'.code -> { // RIS: reset to the first state.
                reset()
                mMainBuffer.clearTranscript()
                blockClear(0, 0, mColumns, mRows)
                setCursorPosition(0, 0)
            }
            'D'.code -> doLinefeed() // IND
            'E'.code -> { // NEL: next line.
                setCursorCol(if (isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE)) mLeftMargin else 0)
                doLinefeed()
            }
            'F'.code -> setCursorRowCol(0, mBottomMargin - 1) // The cursor to the lower left corner.
            'H'.code -> mTabStop[cursorCol] = true // HTS: set a tab stop.
            'M'.code -> { // RI, reverse index: move up, or scroll down at the top margin.
                if (cursorRow <= mTopMargin) {
                    screen.blockCopy(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, mBottomMargin - (mTopMargin + 1), mLeftMargin, mTopMargin + 1)
                    blockClear(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin)
                } else {
                    cursorRow--
                }
            }
            'N'.code, '0'.code -> {} // SS2 and SS3: ignore.
            'P'.code -> { // DCS
                mOSCOrDeviceControlArgs.setLength(0)
                continueSequence(ESC_P)
            }
            '['.code -> continueSequence(ESC_CSI)
            '='.code -> setDecsetinternalBit(DECSET_BIT_APPLICATION_KEYPAD, true) // DECKPAM
            ']'.code -> { // OSC
                mOSCOrDeviceControlArgs.setLength(0)
                continueSequence(ESC_OSC)
            }
            '>'.code -> setDecsetinternalBit(DECSET_BIT_APPLICATION_KEYPAD, false) // DECKPNM
            '_'.code -> continueSequence(ESC_APC)
            else -> unknownSequence(b)
        }
    }

    /** DECSC: save the cursor (https://vt100.net/docs/vt510-rm/DECSC). See [restoreCursor]. */
    private fun saveCursor() {
        val state = if (screen === mMainBuffer) mSavedStateMain else mSavedStateAlt
        state.mSavedCursorRow = cursorRow
        state.mSavedCursorCol = cursorCol
        state.mSavedEffect = mEffect
        state.mSavedForeColor = mForeColor
        state.mSavedBackColor = mBackColor
        state.mSavedDecFlags = mCurrentDecSetFlags
        state.mUseLineDrawingG0 = mUseLineDrawingG0
        state.mUseLineDrawingG1 = mUseLineDrawingG1
        state.mUseLineDrawingUsesG0 = mUseLineDrawingUsesG0
    }

    /** DECRC: restore the cursor (https://vt100.net/docs/vt510-rm/DECRC). See [saveCursor]. */
    private fun restoreCursor() {
        val state = if (screen === mMainBuffer) mSavedStateMain else mSavedStateAlt
        setCursorRowCol(state.mSavedCursorRow, state.mSavedCursorCol)
        mEffect = state.mSavedEffect
        mForeColor = state.mSavedForeColor
        mBackColor = state.mSavedBackColor
        val mask = DECSET_BIT_AUTOWRAP or DECSET_BIT_ORIGIN_MODE
        mCurrentDecSetFlags = (mCurrentDecSetFlags and mask.inv()) or (state.mSavedDecFlags and mask)
        mUseLineDrawingG0 = state.mUseLineDrawingG0
        mUseLineDrawingG1 = state.mUseLineDrawingG1
        mUseLineDrawingUsesG0 = state.mUseLineDrawingUsesG0
    }

    /** After CSI (ESC [). */
    private fun doCsi(b: Int) {
        when (b) {
            '!'.code -> continueSequence(ESC_CSI_EXCLAMATION)
            '"'.code -> continueSequence(ESC_CSI_DOUBLE_QUOTE)
            '\''.code -> continueSequence(ESC_CSI_SINGLE_QUOTE)
            '$'.code -> continueSequence(ESC_CSI_DOLLAR)
            '*'.code -> continueSequence(ESC_CSI_ARGS_ASTERIX)
            '@'.code -> { // ICH: insert n spaces.
                mAboutToAutoWrap = false
                val columnsAfterCursor = mColumns - cursorCol
                val spacesToInsert = minOf(getArg0(1), columnsAfterCursor)
                val charsToMove = columnsAfterCursor - spacesToInsert
                screen.blockCopy(cursorCol, cursorRow, charsToMove, 1, cursorCol + spacesToInsert, cursorRow)
                blockClear(cursorCol, cursorRow, spacesToInsert)
            }
            'A'.code -> setCursorRow(maxOf(0, cursorRow - getArg0(1))) // CUU: up n rows.
            'B'.code -> setCursorRow(minOf(mRows - 1, cursorRow + getArg0(1))) // CUD: down n rows.
            // CUF: forward n columns. HPR (ECMA-48): the same.
            'C'.code, 'a'.code -> setCursorCol(minOf(mRightMargin - 1, cursorCol + getArg0(1)))
            'D'.code -> setCursorCol(maxOf(mLeftMargin, cursorCol - getArg0(1))) // CUB: back n columns.
            'E'.code -> setCursorPosition(0, cursorRow + getArg0(1)) // CNL: next line (ECMA-48).
            'F'.code -> setCursorPosition(0, cursorRow - getArg0(1)) // CPL: previous line (ECMA-48).
            'G'.code -> setCursorCol(minOf(maxOf(1, getArg0(1)), mColumns) - 1) // CHA: to column n.
            // CUP and HVP: to the row and column.
            'H'.code, 'f'.code -> setCursorPosition(getArg1(1) - 1, getArg0(1) - 1)
            'I'.code -> setCursorCol(nextTabStop(getArg0(1))) // CHT: forward n tab stops.
            'J'.code -> { // ED: erase in the display. ED ignores the scroll margins.
                when (getArg0(0)) {
                    0 -> { // From the cursor to the end of the screen, inclusive (default).
                        blockClear(cursorCol, cursorRow, mColumns - cursorCol)
                        blockClear(0, cursorRow + 1, mColumns, mRows - (cursorRow + 1))
                    }
                    1 -> { // From the start of the screen to the cursor, inclusive.
                        blockClear(0, 0, mColumns, cursorRow)
                        blockClear(0, cursorRow, cursorCol + 1)
                    }
                    2 -> blockClear(0, 0, mColumns, mRows) // All of the display. The cursor does not move.
                    3 -> mMainBuffer.clearTranscript() // The scroll history (xterm).
                    else -> { unknownSequence(b); return }
                }
                mAboutToAutoWrap = false
            }
            'K'.code -> { // EL: erase in the line.
                when (getArg0(0)) {
                    0 -> blockClear(cursorCol, cursorRow, mColumns - cursorCol) // From the cursor to the end, inclusive (default).
                    1 -> blockClear(0, cursorRow, cursorCol + 1) // From the start to the cursor, inclusive.
                    2 -> blockClear(0, cursorRow, mColumns) // All of the line.
                    else -> { unknownSequence(b); return }
                }
                mAboutToAutoWrap = false
            }
            'L'.code -> { // IL: insert n lines.
                val linesAfterCursor = mBottomMargin - cursorRow
                val linesToInsert = minOf(getArg0(1), linesAfterCursor)
                val linesToMove = linesAfterCursor - linesToInsert
                screen.blockCopy(0, cursorRow, mColumns, linesToMove, 0, cursorRow + linesToInsert)
                blockClear(0, cursorRow, mColumns, linesToInsert)
            }
            'M'.code -> { // DL: delete n lines.
                mAboutToAutoWrap = false
                val linesAfterCursor = mBottomMargin - cursorRow
                val linesToDelete = minOf(getArg0(1), linesAfterCursor)
                val linesToMove = linesAfterCursor - linesToDelete
                screen.blockCopy(0, cursorRow + linesToDelete, mColumns, linesToMove, 0, cursorRow)
                blockClear(0, cursorRow + linesToMove, mColumns, linesToDelete)
            }
            'P'.code -> {
                // DCH: delete n chars (https://vt100.net/docs/vt510-rm/DCH). It deletes at most the chars up to the
                // right margin. The rest moves left with its attributes. Blanks with no attributes fill the right side.
                mAboutToAutoWrap = false
                val cellsAfterCursor = mColumns - cursorCol
                val cellsToDelete = minOf(getArg0(1), cellsAfterCursor)
                val cellsToMove = cellsAfterCursor - cellsToDelete
                screen.blockCopy(cursorCol + cellsToDelete, cursorRow, cellsToMove, 1, cursorCol, cursorRow)
                blockClear(cursorCol + cellsToMove, cursorRow, cellsToDelete)
            }
            'S'.code -> repeat(getArg0(1)) { scrollDownOneLine() } // SU: scroll up n lines (default 1).
            'T'.code -> {
                if (mArgIndex == 0) {
                    // SD: scroll down n lines (default 1). https://vt100.net/docs/vt510-rm/SD
                    // n new lines show at the top, n old lines go away at the bottom.
                    val linesBetweenTopAndBottomMargins = mBottomMargin - mTopMargin
                    val linesToScroll = minOf(linesBetweenTopAndBottomMargins, getArg0(1))
                    screen.blockCopy(
                        mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, linesBetweenTopAndBottomMargins - linesToScroll,
                        mLeftMargin, mTopMargin + linesToScroll,
                    )
                    blockClear(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, linesToScroll)
                } else {
                    // CSI func;startx;starty;firstrow;lastrow T: highlight mouse tracking.
                    unimplementedSequence(b)
                }
            }
            // ECH: erase n chars (default 1). FIXME: does it clear the attributes?
            'X'.code -> {
                mAboutToAutoWrap = false
                screen.blockSet(cursorCol, cursorRow, minOf(getArg0(1), mColumns - cursorCol), 1, ' '.code, style)
            }
            'Z'.code -> { // CBT: back n tab stops.
                var numberOfTabs = getArg0(1)
                var newCol = mLeftMargin
                for (i in cursorCol - 1 downTo 0) {
                    if (mTabStop[i] && --numberOfTabs == 0) {
                        newCol = maxOf(i, mLeftMargin)
                        break
                    }
                }
                cursorCol = newCol
            }
            '?'.code -> continueSequence(ESC_CSI_QUESTIONMARK) // A private parameter byte.
            '>'.code -> continueSequence(ESC_CSI_BIGGERTHAN) // A private parameter byte.
            '<'.code, '='.code -> continueSequence(ESC_CSI_UNSUPPORTED_PARAMETER_BYTE) // Private parameter bytes.
            '`'.code -> setCursorColRespectingOriginMode(getArg0(1) - 1) // HPA: to column n.
            'b'.code -> { // REP: repeat the last graphic char n times.
                if (mLastEmittedCodePoint != -1) repeat(getArg0(1)) { emitCodePoint(mLastEmittedCodePoint) }
            }
            // DA1, the primary device attributes, for no argument or 0. 64 is the service class (VT420).
            // tmux keeps it. The attributes after it are as xterm sends them.
            'c'.code -> if (getArg0(0) == 0) mSession.write("\u001b[?64;1;2;6;9;15;18;21;22c")
            'd'.code -> setCursorRow(minOf(maxOf(1, getArg0(1)), mRows) - 1) // VPA: to row n.
            'e'.code -> setCursorPosition(cursorCol, cursorRow + getArg0(1)) // VPR (ECMA-48): down n rows.
            'g'.code -> when (getArg0(0)) { // TBC: clear tab stops. Other values do nothing.
                0 -> mTabStop[cursorCol] = false
                3 -> for (i in 0 until mColumns) mTabStop[i] = false
            }
            'h'.code -> doSetMode(true) // SM
            'l'.code -> doSetMode(false) // RM
            'm'.code -> selectGraphicRendition() // SGR
            'n'.code -> when (getArg0(0)) { // DSR: device status report (ECMA-48).
                5 -> { // The terminal is OK: ESC [ 0 n.
                    val dsr = byteArrayOf(27, '['.code.toByte(), '0'.code.toByte(), 'n'.code.toByte())
                    mSession.write(dsr, 0, dsr.size)
                }
                6 -> mSession.write(String.format(Locale.US, "\u001b[%d;%dR", cursorRow + 1, cursorCol + 1)) // CPR: the cursor position.
            }
            'r'.code -> {
                // DECSTBM: the top and bottom margins (https://vt100.net/docs/vt510-rm/DECSTBM.html). The top defaults
                // to 1, the bottom to mRows. The sequence counts from 1 and we count from 0, so the top gets -1. The
                // bottom stays: we keep the first row below the region. The region has at least 2 rows.
                mTopMargin = maxOf(0, minOf(getArg0(1) - 1, mRows - 2))
                mBottomMargin = maxOf(mTopMargin + 2, minOf(getArg1(mRows), mRows))
                // DECSTBM moves the cursor to column 1, row 1, in origin mode.
                setCursorPosition(0, 0)
            }
            's'.code -> {
                if (isDecsetInternalBitSet(DECSET_BIT_LEFTRIGHT_MARGIN_MODE)) {
                    // DECSLRM: the left and right margins. It moves the cursor to column 1, row 1.
                    mLeftMargin = minOf(getArg0(1) - 1, mColumns - 2)
                    mRightMargin = maxOf(mLeftMargin + 1, minOf(getArg1(mColumns), mColumns))
                    setCursorPosition(0, 0)
                } else {
                    // ANSI.SYS save cursor, only with DECLRMM off.
                    saveCursor()
                }
            }
            't'.code -> when (getArg0(0)) { // Window operations (dtterm and xterm).
                11 -> mSession.write("\u001b[1t") // The window state: open.
                13 -> mSession.write("\u001b[3;0;0t") // The window position.
                14 -> mSession.write(String.format(Locale.US, "\u001b[4;%d;%dt", mRows * mCellHeightPixels, mColumns * mCellWidthPixels)) // The text area in pixels.
                16 -> mSession.write(String.format(Locale.US, "\u001b[6;%d;%dt", mCellHeightPixels, mCellWidthPixels)) // The cell size in pixels.
                18 -> mSession.write(String.format(Locale.US, "\u001b[8;%d;%dt", mRows, mColumns)) // The text area in chars.
                // The screen in chars: the same as the view, because the shell cannot resize the view.
                19 -> mSession.write(String.format(Locale.US, "\u001b[9;%d;%dt", mRows, mColumns))
                // The icon label and the window title: not sent, for security.
                20 -> mSession.write("\u001b]LIconLabel\u001b\\")
                21 -> mSession.write("\u001b]l\u001b\\")
                22 -> { // Push the title (22;0 both, 22;1 icon, 22;2 window). Keep at most 20.
                    mTitleStack.add(title)
                    if (mTitleStack.size > 20) mTitleStack.removeAt(0)
                }
                23 -> if (mTitleStack.isNotEmpty()) title = mTitleStack.removeAt(mTitleStack.size - 1) // Pop the title.
            }
            'u'.code -> restoreCursor() // ANSI.SYS restore cursor.
            ' '.code -> continueSequence(ESC_CSI_ARGS_SPACE)
            else -> parseArg(b)
        }
    }

    /** SGR: the graphic rendition. See https://en.wikipedia.org/wiki/ANSI_escape_code#SGR */
    private fun selectGraphicRendition() {
        if (mArgIndex >= mArgs.size) mArgIndex = mArgs.size - 1
        var i = -1
        while (++i <= mArgIndex) {
            // Skip a sub-parameter with no parameter before it.
            if (mArgsSubParamsBitSet and (1 shl i) != 0) continue

            var code = getArg(i, 0, false)
            if (code < 0) {
                if (mArgIndex > 0) continue else code = 0
            }
            when (code) {
                0 -> { // Reset.
                    mForeColor = TextStyle.COLOR_INDEX_FOREGROUND
                    mBackColor = TextStyle.COLOR_INDEX_BACKGROUND
                    mEffect = 0
                }
                1 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_BOLD
                2 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_DIM
                3 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_ITALIC
                4 -> {
                    if (i + 1 <= mArgIndex && mArgsSubParamsBitSet and (1 shl (i + 1)) != 0) {
                        // A sub-parameter: the underline style (https://sw.kovidgoyal.net/kitty/underlines/).
                        // 0 is no underline. Each other style shows as one underline.
                        i++
                        mEffect = if (mArgs[i] == 0) mEffect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE.inv()
                        else mEffect or TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE
                    } else {
                        mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE
                    }
                }
                5 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_BLINK
                7 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_INVERSE
                8 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE
                9 -> mEffect = mEffect or TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH
                10, 11 -> {} // Leave or enter the alternate char set (TERM=linux): ignore.
                22 -> mEffect = mEffect and (TextStyle.CHARACTER_ATTRIBUTE_BOLD or TextStyle.CHARACTER_ATTRIBUTE_DIM).inv() // Normal intensity.
                23 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_ITALIC.inv() // Not italic. TERM=screen: no standout.
                24 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE.inv()
                25 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_BLINK.inv()
                27 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE.inv()
                28 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE.inv()
                29 -> mEffect = mEffect and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH.inv()
                in 30..37 -> mForeColor = code - 30
                38, 48, 58 -> {
                    // The extended foreground (38), background (48) or underline (58) color:
                    // "2;R;G;B" for a 24-bit color, or "5;INDEX" for a color index.
                    if (i + 2 > mArgIndex) continue
                    val firstArg = mArgs[i + 1]
                    if (firstArg == 2) {
                        if (i + 4 > mArgIndex) {
                            Logger.logWarn(mClient, LOG_TAG, "Too few CSI$code;2 RGB arguments")
                        } else {
                            val red = getArg(i + 2, 0, false)
                            val green = getArg(i + 3, 0, false)
                            val blue = getArg(i + 4, 0, false)
                            if (red < 0 || green < 0 || blue < 0 || red > 255 || green > 255 || blue > 255) {
                                finishSequenceAndLogError("Invalid RGB: $red,$green,$blue")
                            } else {
                                val argbColor = 0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
                                when (code) {
                                    38 -> mForeColor = argbColor
                                    48 -> mBackColor = argbColor
                                    58 -> mUnderlineColor = argbColor
                                }
                            }
                            i += 4
                        }
                    } else if (firstArg == 5) {
                        val color = getArg(i + 2, 0, false)
                        i += 2
                        if (color >= 0 && color < TextStyle.NUM_INDEXED_COLORS) {
                            when (code) {
                                38 -> mForeColor = color
                                48 -> mBackColor = color
                                58 -> mUnderlineColor = color
                            }
                        } else {
                            if (LOG_ESCAPE_SEQUENCES) Logger.logWarn(mClient, LOG_TAG, "Invalid color index: $color")
                        }
                    } else {
                        finishSequenceAndLogError("Invalid ISO-8613-3 SGR first argument: $firstArg")
                    }
                }
                39 -> mForeColor = TextStyle.COLOR_INDEX_FOREGROUND
                in 40..47 -> mBackColor = code - 40
                49 -> mBackColor = TextStyle.COLOR_INDEX_BACKGROUND
                59 -> mUnderlineColor = TextStyle.COLOR_INDEX_FOREGROUND
                in 90..97 -> mForeColor = code - 90 + 8 // Bright foreground (aixterm).
                in 100..107 -> mBackColor = code - 100 + 8 // Bright background (aixterm).
                else -> if (LOG_ESCAPE_SEQUENCES) Logger.logWarn(mClient, LOG_TAG, String.format("SGR unknown code %d", code))
            }
        }
    }

    private fun doOsc(b: Int) {
        when (b) {
            7 -> doOscSetTextParameters("\u0007") // BEL ends the string.
            27 -> continueSequence(ESC_OSC_ESC)
            else -> collectOSCArgs(b)
        }
    }

    private fun doOscEsc(b: Int) {
        if (b == '\\'.code) {
            doOscSetTextParameters("\u001b\\")
        } else {
            // ESC with no \ after it: keep the ESC and the char in the string.
            collectOSCArgs(27)
            collectOSCArgs(b)
            continueSequence(ESC_OSC)
        }
    }

    /** OSC: set text parameters. BEL or ST ended the string; the reply uses the same terminator. */
    private fun doOscSetTextParameters(bellOrStringTerminator: String) {
        var value = -1
        var textParameter = ""
        // The number before the first ';'.
        for (i in 0 until mOSCOrDeviceControlArgs.length) {
            val b = mOSCOrDeviceControlArgs[i]
            if (b == ';') {
                textParameter = mOSCOrDeviceControlArgs.substring(i + 1)
                break
            } else if (b in '0'..'9') {
                value = (if (value < 0) 0 else value * 10) + (b - '0')
            } else {
                unknownSequence(b.code)
                return
            }
        }

        when (value) {
            0, 1, 2 -> title = textParameter // The icon name and the window title.
            4 -> {
                // 4;c;spec: set color c (0 to 255) to the spec (XParseColor). There can be more pairs.
                // FIXME: xterm replies with the color for a spec of "?". This does not.
                var colorIndex = -1
                var parsingPairStart = -1
                var i = 0
                while (true) {
                    val endOfInput = i == textParameter.length
                    val b = if (endOfInput) ';' else textParameter[i]
                    if (b == ';') {
                        if (parsingPairStart < 0) {
                            parsingPairStart = i + 1
                        } else {
                            if (colorIndex < 0 || colorIndex > 255) {
                                unknownSequence(b.code)
                                return
                            }
                            mColors.tryParseColor(colorIndex, textParameter.substring(parsingPairStart, i))
                            mSession.onColorsChanged()
                            colorIndex = -1
                            parsingPairStart = -1
                        }
                    } else if (parsingPairStart >= 0) {
                        // In the color spec, after the index.
                    } else if (b in '0'..'9') {
                        colorIndex = (if (colorIndex < 0) 0 else colorIndex * 10) + (b - '0')
                    } else {
                        unknownSequence(b.code)
                        return
                    }
                    if (endOfInput) break
                    i++
                }
            }
            10, 11, 12 -> {
                // Set the foreground (10), background (11) or cursor (12) color. One OSC can set the next ones too.
                // "?" asks for the current color.
                var specialIndex = TextStyle.COLOR_INDEX_FOREGROUND + (value - 10)
                var lastSemiIndex = 0
                var charIndex = 0
                while (true) {
                    val endOfInput = charIndex == textParameter.length
                    if (endOfInput || textParameter[charIndex] == ';') {
                        val colorSpec = textParameter.substring(lastSemiIndex, charIndex)
                        if (colorSpec == "?") {
                            // Reply as xterm and gnome-terminal do.
                            val rgb = mColors.mCurrentColors[specialIndex]
                            val r = 65535 * ((rgb and 0x00FF0000) shr 16) / 255
                            val g = 65535 * ((rgb and 0x0000FF00) shr 8) / 255
                            val b = 65535 * (rgb and 0x000000FF) / 255
                            mSession.write(
                                "\u001b]$value;rgb:" + String.format(Locale.US, "%04x", r) + "/" + String.format(Locale.US, "%04x", g) + "/" +
                                    String.format(Locale.US, "%04x", b) + bellOrStringTerminator,
                            )
                        } else {
                            mColors.tryParseColor(specialIndex, colorSpec)
                            mSession.onColorsChanged()
                        }
                        specialIndex++
                        if (endOfInput || specialIndex > TextStyle.COLOR_INDEX_CURSOR || ++charIndex >= textParameter.length) break
                        lastSemiIndex = charIndex
                    }
                    charIndex++
                }
            }
            52 -> {
                // Set the clipboard. Skip the selection parameter before the data.
                val startIndex = textParameter.indexOf(";") + 1
                try {
                    val clipboardText = String(Base64.decode(textParameter.substring(startIndex), 0), Charsets.UTF_8)
                    mSession.onCopyTextToClipboard(clipboardText)
                } catch (e: Exception) {
                    Logger.logError(mClient, LOG_TAG, "OSC Manipulate selection, invalid string '$textParameter")
                }
            }
            104 -> {
                // 104;c: reset color c to the default. There can be more numbers. No number resets all colors.
                if (textParameter.isEmpty()) {
                    mColors.reset()
                    mSession.onColorsChanged()
                } else {
                    var lastIndex = 0
                    var charIndex = 0
                    while (true) {
                        val endOfInput = charIndex == textParameter.length
                        if (endOfInput || textParameter[charIndex] == ';') {
                            try {
                                val colorToReset = Integer.parseInt(textParameter.substring(lastIndex, charIndex))
                                mColors.reset(colorToReset)
                                mSession.onColorsChanged()
                                if (endOfInput) break
                                charIndex++
                                lastIndex = charIndex
                            } catch (e: NumberFormatException) {
                                // Ignore.
                            }
                        }
                        charIndex++
                    }
                }
            }
            // Reset the foreground (110), background (111) or cursor (112) color.
            110, 111, 112 -> {
                mColors.reset(TextStyle.COLOR_INDEX_FOREGROUND + (value - 110))
                mSession.onColorsChanged()
            }
            119 -> {} // Reset the highlight color.
            else -> unknownParameter(value)
        }
        finishSequence()
    }

    private fun blockClear(sx: Int, sy: Int, w: Int, h: Int = 1) = screen.blockSet(sx, sy, w, h, ' '.code, style)

    /** The style of new text: the current colors and effect. */
    private val style: Long
        get() = TextStyle.encode(mForeColor, mBackColor, mEffect)

    /** SM (CSI n h) and RM (CSI n l): set or reset an ANSI mode. */
    private fun doSetMode(newValue: Boolean) {
        when (val modeBit = getArg0(0)) {
            4 -> mInsertMode = newValue // IRM: insert or replace.
            20 -> unknownParameter(modeBit) // LNM: https://vt100.net/docs/vt510-rm/LNM
            34 -> {} // Normal cursor visibility (TERM=screen).
            else -> unknownParameter(modeBit)
        }
    }

    /** Moves the cursor. In origin mode the position is inside the margins. [setCursorRowCol] ignores origin mode. */
    private fun setCursorPosition(x: Int, y: Int) {
        val originMode = isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE)
        val effectiveTopMargin = if (originMode) mTopMargin else 0
        val effectiveBottomMargin = if (originMode) mBottomMargin else mRows
        val effectiveLeftMargin = if (originMode) mLeftMargin else 0
        val effectiveRightMargin = if (originMode) mRightMargin else mColumns
        val newRow = maxOf(effectiveTopMargin, minOf(effectiveTopMargin + y, effectiveBottomMargin - 1))
        val newCol = maxOf(effectiveLeftMargin, minOf(effectiveLeftMargin + x, effectiveRightMargin - 1))
        setCursorRowCol(newRow, newCol)
    }

    private fun scrollDownOneLine() {
        scrollCounter++
        val currentStyle = style
        if (mLeftMargin != 0 || mRightMargin != mColumns) {
            // Left or right margins: nothing goes into the history. Move up only the part between the margins,
            // and clear its bottom row.
            screen.blockCopy(mLeftMargin, mTopMargin + 1, mRightMargin - mLeftMargin, mBottomMargin - mTopMargin - 1, mLeftMargin, mTopMargin)
            screen.blockSet(mLeftMargin, mBottomMargin - 1, mRightMargin - mLeftMargin, 1, ' '.code, currentStyle)
        } else {
            screen.scrollDownOneLine(mTopMargin, mBottomMargin, currentStyle)
        }
    }

    /**
     * Parses the next char of a parameter. ';' separates parameters and ':' sub-parameters. As xterm and
     * alacritty do, both share one space of 32 (the vt100 had 16). A value above 9999 becomes 9999.
     * No value is -1: the default of the sequence (mostly 1).
     * See https://vt100.net/docs/vt510-rm/chapter4.html#S4.3.3 and https://github.com/alacritty/vte/issues/22
     */
    private fun parseArg(b: Int) {
        if (b in '0'.code..'9'.code) {
            if (mArgIndex < mArgs.size) {
                val oldValue = mArgs[mArgIndex]
                val thisDigit = b - '0'.code
                mArgs[mArgIndex] = minOf(if (oldValue >= 0) oldValue * 10 + thisDigit else thisDigit, 9999)
            }
            continueSequence(mEscapeState)
        } else if (b == ';'.code || b == ':'.code) {
            if (mArgIndex + 1 < mArgs.size) {
                mArgIndex++
                if (b == ':'.code) mArgsSubParamsBitSet = mArgsSubParamsBitSet or (1 shl mArgIndex)
            } else {
                logError("Too many parameters when in state: $mEscapeState")
            }
            continueSequence(mEscapeState)
        } else {
            unknownSequence(b)
        }
    }

    private fun getArg0(defaultValue: Int) = getArg(0, defaultValue, true)

    private fun getArg1(defaultValue: Int) = getArg(1, defaultValue, true)

    private fun getArg(index: Int, defaultValue: Int, treatZeroAsDefault: Boolean): Int {
        val result = mArgs[index]
        return if (result < 0 || (result == 0 && treatZeroAsDefault)) defaultValue else result
    }

    private fun collectOSCArgs(b: Int) {
        if (mOSCOrDeviceControlArgs.length < MAX_OSC_STRING_LENGTH) {
            mOSCOrDeviceControlArgs.appendCodePoint(b)
            continueSequence(mEscapeState)
        } else {
            unknownSequence(b)
        }
    }

    private fun unimplementedSequence(b: Int) {
        logError("Unimplemented sequence char '${b.toChar()}' (U+${String.format("%04x", b)})")
        finishSequence()
    }

    private fun unknownSequence(b: Int) {
        logError("Unknown sequence char '${b.toChar()}' (numeric value=$b)")
        finishSequence()
    }

    private fun unknownParameter(parameter: Int) {
        logError("Unknown parameter: $parameter")
        finishSequence()
    }

    private fun logError(errorType: String) {
        if (!LOG_ESCAPE_SEQUENCES) return
        val buf = StringBuilder(errorType).append(", escapeState=").append(mEscapeState)
        var firstArg = true
        if (mArgIndex >= mArgs.size) mArgIndex = mArgs.size - 1
        for (i in 0..mArgIndex) {
            val value = mArgs[i]
            if (value >= 0) {
                buf.append(if (firstArg) ", args={" else ",")
                firstArg = false
                buf.append(value)
            }
        }
        if (!firstArg) buf.append('}')
        finishSequenceAndLogError(buf.toString())
    }

    private fun finishSequenceAndLogError(error: String) {
        if (LOG_ESCAPE_SEQUENCES) Logger.logWarn(mClient, LOG_TAG, error)
        finishSequence()
    }

    private fun finishSequence() {
        mEscapeState = ESC_NONE
    }

    /** Writes a code point to the screen at the cursor. */
    private fun emitCodePoint(codePointIn: Int) {
        mLastEmittedCodePoint = codePointIn
        var codePoint = codePointIn
        if (if (mUseLineDrawingUsesG0) mUseLineDrawingG0 else mUseLineDrawingG1) {
            // The DEC line drawing set: https://vt100.net/docs/vt102-ug/table5-15.html
            val i = codePoint - '_'.code
            if (i in LINE_DRAWING.indices) codePoint = LINE_DRAWING[i].code
            else if (codePoint == '0'.code) codePoint = '█'.code // Solid block.
        }

        val autoWrap = isDecsetInternalBitSet(DECSET_BIT_AUTOWRAP)
        val displayWidth = WcWidth.width(codePoint)
        val cursorInLastColumn = cursorCol == mRightMargin - 1

        if (autoWrap) {
            if (cursorInLastColumn && ((mAboutToAutoWrap && displayWidth == 1) || displayWidth == 2)) {
                screen.setLineWrap(cursorRow)
                cursorCol = mLeftMargin
                if (cursorRow + 1 < mBottomMargin) cursorRow++ else scrollDownOneLine()
            }
        } else if (cursorInLastColumn && displayWidth == 2) {
            // A wide char in the last column with autowrap off: ignore it. The correct result is not clear.
            return
        }

        if (mInsertMode && displayWidth > 0) {
            // Move the text right to make space.
            val destCol = cursorCol + displayWidth
            if (destCol < mRightMargin) screen.blockCopy(cursorCol, cursorRow, mRightMargin - destCol, 1, destCol, cursorRow)
        }

        val offsetDueToCombiningChar = if (displayWidth <= 0 && cursorCol > 0 && !mAboutToAutoWrap) 1 else 0
        // Termux saw column -1 here (an ArrayIndexOutOfBoundsException in TerminalRow.setChar()), maybe from
        // a change of the cursor in another thread. Keep the column at 0 or more.
        val column = maxOf(0, cursorCol - offsetDueToCombiningChar)
        screen.setChar(column, cursorRow, codePoint, style)

        if (autoWrap && displayWidth > 0) mAboutToAutoWrap = cursorCol == mRightMargin - displayWidth

        cursorCol = minOf(cursorCol + displayWidth, mRightMargin - 1)
    }

    private fun setCursorRow(row: Int) {
        cursorRow = row
        mAboutToAutoWrap = false
    }

    private fun setCursorCol(col: Int) {
        cursorCol = col
        mAboutToAutoWrap = false
    }

    /** Moves the cursor to the column, inside the margins in origin mode. */
    private fun setCursorColRespectingOriginMode(col: Int) = setCursorPosition(col, cursorRow)

    /** Moves the cursor to the row and column, inside the screen. Ignores origin mode, unlike [setCursorPosition]. */
    private fun setCursorRowCol(row: Int, col: Int) {
        cursorRow = maxOf(0, minOf(row, mRows - 1))
        cursorCol = maxOf(0, minOf(col, mColumns - 1))
        mAboutToAutoWrap = false
    }

    fun clearScrollCounter() {
        scrollCounter = 0
    }

    /** Resets the terminal state, so that the user can use it again whatever the state was. */
    fun reset() {
        setCursorStyle()
        mArgIndex = 0
        mContinueSequence = false
        mEscapeState = ESC_NONE
        mInsertMode = false
        mTopMargin = 0
        mLeftMargin = 0
        mBottomMargin = mRows
        mRightMargin = mColumns
        mAboutToAutoWrap = false
        mForeColor = TextStyle.COLOR_INDEX_FOREGROUND
        mBackColor = TextStyle.COLOR_INDEX_BACKGROUND
        setDefaultTabStops()

        mUseLineDrawingG0 = false
        mUseLineDrawingG1 = false
        mUseLineDrawingUsesG0 = true

        for (s in arrayOf(mSavedStateMain, mSavedStateAlt)) {
            s.mSavedForeColor = TextStyle.COLOR_INDEX_FOREGROUND
            s.mSavedBackColor = TextStyle.COLOR_INDEX_BACKGROUND
            s.mSavedCursorRow = 0
            s.mSavedCursorCol = 0
            s.mSavedEffect = 0
        }
        mCurrentDecSetFlags = 0
        // Autowrap on at the start is not exact, but it makes the terminal more useful, mostly on a small screen.
        setDecsetinternalBit(DECSET_BIT_AUTOWRAP, true)
        setDecsetinternalBit(DECSET_BIT_CURSOR_ENABLED, true)
        mSavedDecSetFlags = mCurrentDecSetFlags
        mSavedStateMain.mSavedDecFlags = mCurrentDecSetFlags
        mSavedStateAlt.mSavedDecFlags = mCurrentDecSetFlags

        // FIXME: set the terminal driver back to IUTF8 with termios?
        mUtf8Index = 0
        mUtf8ToFollow = 0

        mColors.reset()
        mSession.onColorsChanged()
    }

    fun getSelectedText(x1: Int, y1: Int, x2: Int, y2: Int): String = screen.getSelectedText(x1, y1, x2, y2)

    /**
     * Sends pasted text to the program. Removes ESC and the C1 controls (0x80 to 0x9F), and changes LF and
     * CR LF to CR. With DECSET 2004, puts ESC [ 200 ~ before the text and ESC [ 201 ~ after it.
     */
    fun paste(text: String) {
        val clean = text.replace(PASTE_REMOVE, "").replace(PASTE_NEWLINE, "\r")
        val bracketed = isDecsetInternalBitSet(DECSET_BIT_BRACKETED_PASTE_MODE)
        if (bracketed) mSession.write("\u001b[200~")
        mSession.write(clean)
        if (bracketed) mSession.write("\u001b[201~")
    }

    /** The state that DECSC saves: https://vt100.net/docs/vt510-rm/DECSC */
    private class SavedScreenState {
        var mSavedCursorRow = 0
        var mSavedCursorCol = 0
        var mSavedEffect = 0
        var mSavedForeColor = 0
        var mSavedBackColor = 0
        var mSavedDecFlags = 0
        var mUseLineDrawingG0 = false
        var mUseLineDrawingG1 = false
        var mUseLineDrawingUsesG0 = true
    }

    override fun toString(): String =
        "TerminalEmulator[size=${screen.mColumns}x${screen.mScreenRows}, margins={$mTopMargin,$mRightMargin,$mBottomMargin,$mLeftMargin}]"

    companion object {
        /** Log escape sequences that are unknown or not done. */
        private const val LOG_ESCAPE_SEQUENCES = false

        const val MOUSE_LEFT_BUTTON = 0

        /** The mouse moves with the left button down. */
        const val MOUSE_LEFT_BUTTON_MOVED = 32
        const val MOUSE_WHEELUP_BUTTON = 64
        const val MOUSE_WHEELDOWN_BUTTON = 65

        /** For bad data: https://en.wikipedia.org/wiki/Specials_(Unicode_block)#Replacement_character */
        const val UNICODE_REPLACEMENT_CHAR = 0xFFFD

        // The states of the escape sequence parser.
        private const val ESC_NONE = 0 // Not in an escape sequence.
        private const val ESC = 1 // After ESC: see doEsc().
        private const val ESC_POUND = 2 // ESC #
        private const val ESC_SELECT_LEFT_PAREN = 3 // ESC ( : select the G0 char set.
        private const val ESC_SELECT_RIGHT_PAREN = 4 // ESC ) : select the G1 char set.
        private const val ESC_CSI = 6 // ESC [ (CSI)
        private const val ESC_CSI_QUESTIONMARK = 7 // CSI ?
        private const val ESC_CSI_DOLLAR = 8 // CSI ... $
        private const val ESC_PERCENT = 9 // ESC %
        private const val ESC_OSC = 10 // ESC ] (OSC)
        private const val ESC_OSC_ESC = 11 // ESC in an OSC string.
        private const val ESC_CSI_BIGGERTHAN = 12 // CSI >
        private const val ESC_P = 13 // ESC P (DCS)
        private const val ESC_CSI_QUESTIONMARK_ARG_DOLLAR = 14 // CSI ? ... $
        private const val ESC_CSI_ARGS_SPACE = 15 // CSI ... space
        private const val ESC_CSI_ARGS_ASTERIX = 16 // CSI ... *
        private const val ESC_CSI_DOUBLE_QUOTE = 17 // CSI ... "
        private const val ESC_CSI_SINGLE_QUOTE = 18 // CSI ... '
        private const val ESC_CSI_EXCLAMATION = 19 // CSI !
        private const val ESC_APC = 20 // ESC _ (APC)
        private const val ESC_APC_ESCAPE = 21 // ESC in an APC string.
        private const val ESC_CSI_UNSUPPORTED_PARAMETER_BYTE = 22 // CSI with a parameter byte that is not supported.
        private const val ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE = 23 // CSI with an intermediate byte that is not supported.

        /** The most parameters, sub-parameters included. */
        private const val MAX_ESCAPE_PARAMETERS = 32

        /** Big enough for a normal OSC 52 paste. */
        private const val MAX_OSC_STRING_LENGTH = 8192

        // The DECSET modes, as bits of mCurrentDecSetFlags.
        private const val DECSET_BIT_APPLICATION_CURSOR_KEYS = 1 // DECSET 1
        private const val DECSET_BIT_REVERSE_VIDEO = 1 shl 1 // DECSET 5
        /** DECSET 6, DECOM: the home position and the cursor stay inside the margins. https://vt100.net/docs/vt510-rm/DECOM */
        private const val DECSET_BIT_ORIGIN_MODE = 1 shl 2
        /** DECSET 7, DECAWM: a char at the right border goes to the next line. https://vt100.net/docs/vt510-rm/DECAWM */
        private const val DECSET_BIT_AUTOWRAP = 1 shl 3
        private const val DECSET_BIT_CURSOR_ENABLED = 1 shl 4 // DECSET 25
        private const val DECSET_BIT_APPLICATION_KEYPAD = 1 shl 5 // DECSET 66
        private const val DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE = 1 shl 6 // DECSET 1000: send presses and releases.
        private const val DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT = 1 shl 7 // DECSET 1002: also motion with a button down.
        private const val DECSET_BIT_SEND_FOCUS_EVENTS = 1 shl 8 // DECSET 1004
        private const val DECSET_BIT_MOUSE_PROTOCOL_SGR = 1 shl 9 // DECSET 1006: the SGR mouse protocol.
        private const val DECSET_BIT_BRACKETED_PASTE_MODE = 1 shl 10 // DECSET 2004: see paste().
        private const val DECSET_BIT_LEFTRIGHT_MARGIN_MODE = 1 shl 11 // DECSET 69, DECLRMM.
        private const val DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE = 1 shl 12 // DECSACE. Not a DECSET mode.

        /** The limits and the default of the scroll history, in rows. */
        private const val TERMINAL_TRANSCRIPT_ROWS_MIN = 100
        private const val TERMINAL_TRANSCRIPT_ROWS_MAX = 50000
        private const val DEFAULT_TERMINAL_TRANSCRIPT_ROWS = 2000

        const val TERMINAL_CURSOR_STYLE_BLOCK = 0
        const val TERMINAL_CURSOR_STYLE_UNDERLINE = 1
        const val TERMINAL_CURSOR_STYLE_BAR = 2
        private const val DEFAULT_TERMINAL_CURSOR_STYLE = TERMINAL_CURSOR_STYLE_BLOCK
        private val TERMINAL_CURSOR_STYLES_LIST = intArrayOf(TERMINAL_CURSOR_STYLE_BLOCK, TERMINAL_CURSOR_STYLE_UNDERLINE, TERMINAL_CURSOR_STYLE_BAR)

        private const val LOG_TAG = "TerminalEmulator"

        /**
         * The DEC line drawing chars for '_' to '~': blank, diamond, checker board, HT, FF, CR, LF, degree,
         * plus-minus, NL, VT, the 4 corners, crossing lines, the scan 1 to 9 lines, the 4 tees, vertical line,
         * less or equal, greater or equal, pi, not equal, pound, centered dot.
         * CR ('d') and NL ('h') map to the control chars, as Termux does.
         */
        private const val LINE_DRAWING = " ◆▒␉␌\r␊°±\n␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        private val PASTE_REMOVE = Regex("(\u001B|[\u0080-\u009F])")
        private val PASTE_NEWLINE = Regex("\r?\n")

        /** Maps a DECSET mode number to a DECSET_BIT_* value, or -1. */
        private fun mapDecSetBitToInternalBit(decsetBit: Int): Int = when (decsetBit) {
            1 -> DECSET_BIT_APPLICATION_CURSOR_KEYS
            5 -> DECSET_BIT_REVERSE_VIDEO
            6 -> DECSET_BIT_ORIGIN_MODE
            7 -> DECSET_BIT_AUTOWRAP
            25 -> DECSET_BIT_CURSOR_ENABLED
            66 -> DECSET_BIT_APPLICATION_KEYPAD
            69 -> DECSET_BIT_LEFTRIGHT_MARGIN_MODE
            1000 -> DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE
            1002 -> DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT
            1004 -> DECSET_BIT_SEND_FOCUS_EVENTS
            1006 -> DECSET_BIT_MOUSE_PROTOCOL_SGR
            2004 -> DECSET_BIT_BRACKETED_PASTE_MODE
            else -> -1
        }
    }
}
