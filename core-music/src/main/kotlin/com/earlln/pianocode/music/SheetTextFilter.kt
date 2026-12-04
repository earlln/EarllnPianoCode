package com.earlln.pianocode.music

/**
 * Decides which pieces of text scanned off a page are chord symbols.
 *
 * This is the judgement half of sheet recognition, kept away from the scanner so it can be
 * tested against real pages. Everything here works on plain strings: the words of one
 * recognised line, in reading order.
 */
object SheetTextFilter {

    /** Longer than this and it is prose, not a chord symbol. */
    const val MAX_SYMBOL_LENGTH = 12

    /** Punctuation that clings to a symbol on a scan and means nothing musically. */
    val TRIM_CHARS = setOf(
        '|', '(', ')', '[', ']', '{', '}', ',', '.', ':', ';', '"', '\'', '*', '-',
        '_', '~', '!', '`', '=', '<', '>',
    )

    /**
     * A note letter, an optional accidental, then only the pieces a chord suffix is made of.
     * Words that happen to start on a note letter — "Come", "And", "Every" — fail on their
     * second character, so prose is not mistaken for a chord nobody could read.
     */
    private val CHORD_SHAPE = Regex(
        "^[A-G][#b♯♭]?(maj|min|dim|aug|sus|add|alt|M|m|o|°|ø|Δ|[0-9#b♯♭/()+-]|[A-G])*$"
    )

    /** Strips the punctuation a scan leaves on both ends of a symbol. */
    fun clean(raw: String): String = raw.trim().trim { it in TRIM_CHARS }

    /** True when [text] has the shape of a chord symbol, whether or not it parses. */
    fun looksLikeAChord(text: String): Boolean =
        text.isNotEmpty() && text.length <= MAX_SYMBOL_LENGTH && CHORD_SHAPE.matches(text)

    /** A symbol long enough that it could not be a stray letter: `E/G#`, `F#m7`, `Bm7`. */
    fun isUnmistakableChord(text: String): Boolean =
        text.length >= 2 && ChordParser.isChordSymbol(text, requireUppercaseRoot = true)

    /**
     * Whether a recognised line reads as lyrics rather than as a row of chords.
     *
     * A chord row is nearly all symbols and a lyric row nearly none, so the ratio separates
     * them well — but only when the scanner kept them apart. See [keepsShortSymbol] for what
     * happens when it did not.
     */
    fun looksLikeLyrics(words: List<String>): Boolean {
        if (words.size < 2) return false
        val chordish = words.count { ChordParser.isChordSymbol(clean(it), requireUppercaseRoot = true) }
        return chordish * 2 < words.size
    }

    /**
     * Whether a short symbol at [index] is backed up by the chords around it.
     *
     * Bare `A` and `D` are real chords on a lead sheet and ordinary letters in a sentence,
     * and the line they sit on does not settle it: a scanner regularly merges the chord row
     * with the lyric row printed under it, which makes a genuine chord row read as prose.
     * Dropping every short symbol there converts `F#m7` and `E/G#` while leaving `A` and `D`
     * behind, which puts one page into two keys at once.
     *
     * So the run decides. Look at the unbroken stretch of neighbouring words that all parse
     * as chords: a stretch holding something no lyric would contain — `E/G#`, `C#m7` — or
     * running three words or longer is a chord row, whatever the rest of the line looks like.
     * A lone `A` between two ordinary words is a stretch of one, and stays a word.
     */
    fun runSupportsShortSymbol(words: List<String>, index: Int): Boolean {
        val parses = { word: String ->
            ChordParser.parse(clean(word), requireUppercaseRoot = true) != null
        }
        if (!parses(words[index])) return false

        var start = index
        while (start > 0 && parses(words[start - 1])) start--
        var end = index
        while (end < words.lastIndex && parses(words[end + 1])) end++

        // A run of one has no company at all: on a line carrying lyrics that is the scanner
        // misreading a syllable, however chord-like the reading looks on its own.
        val run = (start..end).map { clean(words[it]) }
        return run.size >= 3 || (run.size >= 2 && run.any { it.length >= 3 })
    }

    /**
     * Picks the chord symbols out of one recognised line.
     *
     * Returns the index of every word to convert. Words that look like chords but were not
     * taken are reported separately by the caller so nothing disappears unexplained.
     */
    fun chordIndices(words: List<String>): List<Int> {
        val lineIsLyric = looksLikeLyrics(words)
        // Hangul on the line proves lyrics are mixed into it. A chord there has to be part
        // of a run of chords; a lone symbol among the words is the scanner misreading a
        // syllable, and converting it stamps a chord into the middle of the lyrics.
        val hasLyricText = words.any { word -> word.any { it.isHangul() } }
        return words.indices.filter { index ->
            val text = clean(words[index])
            when {
                text.isEmpty() || text.length > MAX_SYMBOL_LENGTH -> false
                ChordParser.parse(text, requireUppercaseRoot = true) == null -> false
                hasLyricText -> runSupportsShortSymbol(words, index)
                // Anything long enough to be unmistakable is taken as read.
                text.length >= 3 -> true
                // Short symbols on a plain chord row are fine; on a row the scanner mixed
                // with lyrics they need the company of other chords to earn their place.
                !lineIsLyric -> true
                else -> runSupportsShortSymbol(words, index)
            }
        }
    }

    /**
     * Words that read as chords but were turned down for standing alone among lyrics.
     *
     * A page is read in pieces, and a piece can hold a scrap of the lyric row with the
     * Korean cropped off, where nothing looks wrong. Naming the reason lets that refusal
     * travel with the box and outweigh a later, blinder acceptance.
     */
    fun lyricRejections(words: List<String>): Set<Int> {
        if (words.none { word -> word.any { it.isHangul() } }) return emptySet()
        return words.indices.filter { index ->
            val text = clean(words[index])
            text.isNotEmpty() &&
                text.length <= MAX_SYMBOL_LENGTH &&
                ChordParser.parse(text, requireUppercaseRoot = true) != null &&
                !runSupportsShortSymbol(words, index)
        }.toSet()
    }

    /** One recognised word and the box it sits in, in whatever pixel space the caller uses. */
    data class TextBox(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val height: Int get() = bottom - top
    }

    /**
     * True when [text] is the tail of a chord symbol standing on its own: `sus4`, `m7`, `m`,
     * `maj7`, `7`, `(add2)`, `/D`.
     *
     * A sheet that sets a gap between the root and the rest — `D sus4`, `E m`, `B m7` — is
     * read by the scanner as two words. The root alone parses and is converted; the tail
     * does not start on a note letter, so nothing ever looks at it and it stays as printed.
     * The page then says `C#sus4` with the `sus4` belonging to the old `D`, or `D#` sitting
     * in front of a `m` that was meant to go with it. Anything starting on a note letter or
     * an accidental is left alone: that is the next chord, not the end of this one.
     */
    fun isSplitSuffix(text: String): Boolean {
        val cleaned = clean(text)
        if (cleaned.isEmpty() || cleaned.length > MAX_SYMBOL_LENGTH) return false
        val first = cleaned.first()
        if (first in 'A'..'G' || first in "#b♯♭") return false
        if (cleaned.any { it.isHangul() }) return false
        return ChordParser.parse("C$cleaned") != null
    }

    /**
     * Puts back together the chord symbols a scanner split at a printed gap.
     *
     * A word is joined onto the chord before it only when it is a bare suffix (see
     * [isSplitSuffix]), sits on the same line, starts within about a character's width of
     * where the chord ends, and the two together still read as one chord. The joined box
     * covers both pieces, so the whole of the old symbol is painted over and the converted
     * one is written in its place.
     */
    fun joinSplitSymbols(boxes: List<TextBox>): List<TextBox> {
        val out = mutableListOf<TextBox>()
        for (box in boxes) {
            val previous = out.lastOrNull()
            if (previous != null && belongsTo(previous, box)) {
                out[out.lastIndex] = TextBox(
                    text = previous.text.trimEnd().trimEnd { it in TRIM_CHARS } + clean(box.text),
                    left = minOf(previous.left, box.left),
                    top = minOf(previous.top, box.top),
                    right = maxOf(previous.right, box.right),
                    bottom = maxOf(previous.bottom, box.bottom),
                )
            } else {
                out += box
            }
        }
        return out
    }

    private fun belongsTo(chord: TextBox, tail: TextBox): Boolean {
        if (!isSplitSuffix(tail.text)) return false
        val head = clean(chord.text)
        if (ChordParser.parse(head, requireUppercaseRoot = true) == null) return false
        if (ChordParser.parse(head + clean(tail.text), requireUppercaseRoot = true) == null) return false

        // Same line: the two boxes have to share some height.
        if (maxOf(chord.top, tail.top) >= minOf(chord.bottom, tail.bottom)) return false

        // Close enough to be one symbol: no further than a character's width or so, and not
        // running back over the chord either.
        val height = maxOf(chord.height, tail.height, 1)
        val gap = tail.left - chord.right
        return gap >= -height * MAX_OVERLAP_RATIO && gap <= height * MAX_GAP_RATIO
    }

    /**
     * Words on a line that name a note for something other than harmony.
     *
     * A guitar sheet opens with its tuning — `① = Eb  ④ = Db` — and a note name standing
     * right after `=` is that kind of label: the instrument is tuned that way whatever key
     * the song is played in, so moving it to `D` and `C` makes the legend wrong without
     * moving any chord. Such words are neither converted nor reported as skipped.
     */
    fun labelIndices(words: List<String>): Set<Int> =
        words.indices.filter { index ->
            val raw = words[index].trim()
            val previous = words.getOrNull(index - 1)?.trim().orEmpty()
            clean(raw).isNotEmpty() && (raw.startsWith('=') || previous.endsWith('='))
        }.toSet()

    /**
     * The `A` and `B` of a tablature clef: the letters T, A and B printed one above the other
     * at the start of every TAB staff.
     *
     * Read line by line, each letter is a line of its own, and `A` and `B` alone parse as
     * chords. What gives them away is the stack: an `A` with a `T` just above it or a `B`
     * just below, or a `B` with an `A` just above. Systems on a page sit far further apart
     * than one letter height, so a real `A` chord never has that company.
     */
    fun tabClefIndices(boxes: List<TextBox>): Set<Int> {
        val letters = boxes.map { clean(it.text) }
        fun stacked(upper: Int, lower: Int): Boolean {
            val a = boxes[upper]
            val b = boxes[lower]
            val height = maxOf(a.height, b.height, 1)
            val sharesColumn = maxOf(a.left, b.left) < minOf(a.right, b.right)
            val gap = b.top - a.bottom
            return sharesColumn && gap >= -height * MAX_OVERLAP_RATIO && gap <= height * MAX_TAB_GAP_RATIO
        }
        fun hasAbove(index: Int, letter: String) =
            boxes.indices.any { it != index && letters[it] == letter && stacked(it, index) }
        fun hasBelow(index: Int, letter: String) =
            boxes.indices.any { it != index && letters[it] == letter && stacked(index, it) }

        return boxes.indices.filter { index ->
            when (letters[index]) {
                "A" -> hasAbove(index, "T") || hasBelow(index, "B")
                "B" -> hasAbove(index, "A")
                else -> false
            }
        }.toSet()
    }

    /** How far apart, in letter heights, the letters of a TAB clef may sit. */
    private const val MAX_TAB_GAP_RATIO = 1.5f

    /** How wide a gap between root and suffix still counts as one symbol, in text heights. */
    private const val MAX_GAP_RATIO = 1.1f

    /** How far a suffix's box may run back over its root's and still be read as following it. */
    private const val MAX_OVERLAP_RATIO = 0.3f

    /** Hangul syllables and jamo — the alphabet the lyrics on these sheets are set in. */
    private fun Char.isHangul(): Boolean =
        this in '\uAC00'..'\uD7A3' || this in '\u1100'..'\u11FF' || this in '\u3130'..'\u318F'

    /** How much to trust a symbol, shown next to the low-confidence ones for review. */
    fun confidenceOf(text: String, lineIsLyric: Boolean, hasChordNeighbour: Boolean): Float {
        var score = 0.6f
        // A suffix (m7, maj9, sus4) is strong evidence; a bare letter is weak on its own.
        if (text.length >= 2) score += 0.2f
        if (text.length >= 3) score += 0.1f
        if (text.any { it.isDigit() || it == '#' || it == 'b' }) score += 0.1f
        if (hasChordNeighbour) score += 0.15f
        if (lineIsLyric) score -= 0.35f
        return score.coerceIn(0f, 1f)
    }
}
