package com.earlln.pianocode.sheet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.earlln.pianocode.music.Chord
import com.earlln.pianocode.music.ChordParser
import com.earlln.pianocode.music.SheetTextFilter
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * What one pass over a page found.
 *
 * [missed] matters as much as [chords]: text that looks like a chord but was not taken is
 * text the converter will leave untouched, and a page where only some symbols moved is a
 * page in two keys at once. The screen reports these rather than shipping them quietly.
 */
data class SheetScan(
    val chords: List<DetectedChord>,
    val missed: List<MissedCandidate>,
)

/** Chord-looking text that was not converted, kept so the user can be told what was skipped. */
data class MissedCandidate(
    val text: String,
    val bounds: Rect,
)

/** A chord symbol found on the page, with the box it occupies in the source bitmap. */
data class DetectedChord(
    val id: String,
    val chord: Chord,
    val rawText: String,
    val bounds: Rect,
    val confidence: Float,
) {
    /** Rough text height, used to size the replacement so it matches the page. */
    val textHeight: Int get() = bounds.height()
}

/**
 * Reads chord symbols off a photographed lead sheet.
 *
 * ML Kit gives back text elements with bounding boxes; the work here is telling a chord
 * apart from a lyric, which [SheetTextFilter] decides for a whole recognised line at once.
 * Judging each word alone is what used to lose bare `A` and `D` when the scanner ran the
 * chord row together with the lyrics beneath it.
 */
class SheetChordRecognizer {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Reads the page.
     *
     * A whole lead sheet handed to the recogniser at once puts each chord symbol at around
     * twenty pixels tall, which is where small-text recall falls off — on a real page that
     * cost roughly a quarter of the chords, and the ones it missed stayed in the original
     * key. So the page is also read in overlapping horizontal bands, each enlarged, which
     * puts the same symbols at a size the recogniser is reliable on. The two passes are
     * merged: the bands find what the full page missed, and the overlap keeps a chord that
     * straddles a seam from falling between them.
     */
    suspend fun recognize(bitmap: Bitmap): SheetScan {
        val found = mutableListOf<Candidate>()
        collectInto(found, bitmap, offset = Rect(0, 0, bitmap.width, bitmap.height), scale = 1f)

        for (tile in tilesOf(bitmap)) {
            val scale = scaleFor(tile)
            val prepared = prepareTile(bitmap, tile, scale)
            try {
                collectInto(found, prepared, offset = tile, scale = scale)
            } finally {
                prepared.recycle()
            }
        }

        val merged = dropOddSizes(merge(found))
        var index = 0
        val detected = merged.filter { it.chord != null }.map { candidate ->
            DetectedChord(
                id = "chord-${index++}",
                chord = candidate.chord!!,
                rawText = candidate.text,
                bounds = candidate.bounds,
                confidence = candidate.confidence,
            )
        }
        // Labels (tuning, TAB clef) are not chords that stayed behind, so they are not
        // reported as skipped either.
        val missed = merged.filter { it.chord == null && !it.label }.map {
            MissedCandidate(it.text, it.bounds)
        }

        return SheetScan(
            chords = detected.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left })),
            missed = missed.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left })),
        )
    }

    /** One symbol seen by one pass, before the passes are reconciled. */
    private data class Candidate(
        val text: String,
        val bounds: Rect,
        val chord: Chord?,
        val confidence: Float,
        /** This sighting saw the box standing alone among lyrics. */
        val lyricReject: Boolean = false,
        /** This sighting saw the box as a label — a tuning note or a TAB clef letter. */
        val label: Boolean = false,
    )

    /** Enlarges a tile towards the size the recogniser reads small print most reliably at. */
    private fun scaleFor(tile: Rect): Float =
        (TILE_TARGET_WIDTH.toFloat() / tile.width()).coerceIn(1f, 3.5f)

    /**
     * Crops, enlarges and cleans one tile in a single draw.
     *
     * Printed chord symbols are thin black strokes on paper. Draining the colour and
     * pushing the contrast separates those strokes from the grey the camera puts around
     * them, which is most of what stands between a faint symbol and a legible one.
     */
    private fun prepareTile(source: Bitmap, tile: Rect, scale: Float): Bitmap {
        val width = (tile.width() * scale).toInt().coerceAtLeast(1)
        val height = (tile.height() * scale).toInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(OCR_MATRIX)
        }
        Canvas(output).drawBitmap(source, tile, Rect(0, 0, width, height), paint)
        return output
    }

    /**
     * The page cut into overlapping tiles: a band per system, each split left and right.
     *
     * A full-width band enlarged to fit the recogniser's window leaves each chord symbol
     * only a handful of pixels; halving the width doubles what every glyph gets. Tiles
     * overlap on both axes so a symbol sitting on a seam is whole in the neighbouring tile.
     */
    private fun tilesOf(bitmap: Bitmap): List<Rect> {
        val bandCount = (bitmap.height / 520).coerceIn(3, 9)
        val step = bitmap.height / bandCount
        val overlapY = (step * 0.2f).toInt()
        val columnWidth = bitmap.width / COLUMNS
        val overlapX = (columnWidth * 0.15f).toInt()

        return (0 until bandCount).flatMap { band ->
            val top = (band * step - overlapY).coerceAtLeast(0)
            val bottom = ((band + 1) * step + overlapY).coerceAtMost(bitmap.height)
            (0 until COLUMNS).map { column ->
                Rect(
                    (column * columnWidth - overlapX).coerceAtLeast(0),
                    top,
                    ((column + 1) * columnWidth + overlapX).coerceAtMost(bitmap.width),
                    bottom,
                )
            }
        }.filter { it.width() > 0 && it.height() > 0 }
    }

    private suspend fun collectInto(
        into: MutableList<Candidate>,
        bitmap: Bitmap,
        offset: Rect,
        scale: Float,
    ) {
        val result: Text = suspendCoroutine { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { continuation.resume(it) }
                .addOnFailureListener { continuation.resumeWithException(it) }
        }

        // Rejoin symbols the scanner split at a printed gap (`D sus4` -> `Dsus4`) before
        // anything is judged, so the suffix converts with its root.
        val lines = result.textBlocks.flatMap { it.lines }.map { line ->
            SheetTextFilter.joinSplitSymbols(
                line.elements.mapNotNull { element ->
                    val box = element.boundingBox ?: return@mapNotNull null
                    SheetTextFilter.TextBox(element.text, box.left, box.top, box.right, box.bottom)
                },
            )
        }.filter { it.isNotEmpty() }

        // A TAB clef stacks its letters across lines, so it is found over the whole pass.
        val everyBox = lines.flatten()
        val tabClef = SheetTextFilter.tabClefIndices(everyBox).map { everyBox[it] }.toSet()

        for (elements in lines) {
            val words = elements.map { it.text }
            val labels = SheetTextFilter.labelIndices(words)
            val taken = SheetTextFilter.chordIndices(words).toSet()
            val rejectedAsLyric = SheetTextFilter.lyricRejections(words)
            val lineIsLyric = SheetTextFilter.looksLikeLyrics(words)

            elements.forEachIndexed { position, box ->
                val text = SheetTextFilter.clean(box.text)
                if (text.isEmpty()) return@forEachIndexed

                val isLabel = position in labels || box in tabClef
                val isChord = position in taken && !isLabel
                if (!isChord && !SheetTextFilter.looksLikeAChord(text)) return@forEachIndexed

                into += Candidate(
                    text = text,
                    bounds = Rect(
                        (box.left / scale).toInt() + offset.left,
                        (box.top / scale).toInt() + offset.top,
                        (box.right / scale).toInt() + offset.left,
                        (box.bottom / scale).toInt() + offset.top,
                    ),
                    chord = if (isChord) {
                        ChordParser.parse(text, requireUppercaseRoot = true)
                    } else {
                        null
                    },
                    confidence = SheetTextFilter.confidenceOf(
                        text = text,
                        lineIsLyric = lineIsLyric,
                        hasChordNeighbour = SheetTextFilter.runSupportsShortSymbol(words, position),
                    ),
                    lyricReject = position in rejectedAsLyric,
                    label = isLabel,
                )
            }
        }
    }

    /**
     * Reconciles the passes.
     *
     * The same symbol is usually seen more than once, so overlapping boxes collapse into
     * one. The fuller reading wins — a band that read `C#m7` beats a full-page pass that
     * only caught `C`, and a reading that parses beats one that does not.
     */
    private fun merge(candidates: List<Candidate>): List<Candidate> {
        val kept = mutableListOf<Candidate>()
        for (candidate in candidates.sortedByDescending { it.text.length }) {
            val clash = kept.indexOfFirst { overlaps(it.bounds, candidate.bounds) }
            if (clash < 0) {
                kept += candidate
                continue
            }
            val winner = if (isBetter(candidate, kept[clash])) candidate else kept[clash]
            // One pass seeing the box surrounded by lyrics outweighs another accepting it:
            // the pass that saw the Korean had more of the page to judge by.
            val rejected = candidate.lyricReject || kept[clash].lyricReject
            // Likewise a pass that saw the label for what it is (the `=` before it, the T
            // above it) outweighs one that only saw a lone note name.
            val label = candidate.label || kept[clash].label
            kept[clash] = when {
                label -> winner.copy(chord = null, label = true)
                rejected -> winner.copy(chord = null, lyricReject = true)
                else -> winner
            }
        }
        return kept
    }

    private fun isBetter(candidate: Candidate, existing: Candidate): Boolean = when {
        (candidate.chord != null) != (existing.chord != null) -> candidate.chord != null
        candidate.text.length != existing.text.length -> candidate.text.length > existing.text.length
        else -> candidate.confidence > existing.confidence
    }

    /**
     * Drops readings whose box is the wrong size for a chord symbol.
     *
     * Every chord on a printed page is set in the same size, so the median height of what
     * was found describes them all. A reading far off that median is not a chord: it is a
     * note head, a slur or a stretch of staff that happened to resolve into a letter. Left
     * in, one of those is converted and written back at the size of its own box, stamping a
     * huge letter across the music.
     */
    private fun dropOddSizes(candidates: List<Candidate>): List<Candidate> {
        val chords = candidates.filter { it.chord != null }
        if (chords.size < MIN_FOR_SIZE_CHECK) return candidates

        val median = chords.map { it.bounds.height() }.sorted()[chords.size / 2]
        if (median <= 0) return candidates

        return candidates.map { candidate ->
            val height = candidate.bounds.height()
            val plausible = height >= median * MIN_HEIGHT_RATIO &&
                height <= median * MAX_HEIGHT_RATIO
            // Kept as a missed candidate rather than dropped, so an over-eager filter still
            // shows up in the count of what stayed in the original key.
            if (plausible) candidate else candidate.copy(chord = null)
        }
    }

    /** True when two boxes cover mostly the same ink, so they are the same symbol. */
    private fun overlaps(a: Rect, b: Rect): Boolean {
        val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (width <= 0 || height <= 0) return false
        val shared = width.toLong() * height
        val smaller = minOf(a.width().toLong() * a.height(), b.width().toLong() * b.height())
        return smaller > 0 && shared * 100 / smaller >= 40
    }

    fun close() = recognizer.close()

    private companion object {
        /** Vertical slices the page is cut into, so each symbol keeps more of the frame. */
        const val COLUMNS = 3

        /** Width each tile is enlarged towards before it is read. */
        const val TILE_TARGET_WIDTH = 3000

        /** Drains colour and lifts contrast so thin printed strokes stand off the paper. */
        val OCR_MATRIX = ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix(contrastMatrix(1.7f)))
        }

        private fun contrastMatrix(scale: Float): FloatArray {
            val shift = (-0.5f * scale + 0.5f) * 255f
            return floatArrayOf(
                scale, 0f, 0f, 0f, shift,
                0f, scale, 0f, 0f, shift,
                0f, 0f, scale, 0f, shift,
                0f, 0f, 0f, 1f, 0f,
            )
        }

        /** Below this many readings the median says too little to filter on. */
        const val MIN_FOR_SIZE_CHECK = 5

        /**
         * How far a chord's height may sit from the page's median and still be one.
         * Kept wide: a chord wrongly dropped leaves the page in two keys, while a wrong
         * reading that survives is coloured, listed, and can be switched off.
         */
        const val MIN_HEIGHT_RATIO = 0.45f
        const val MAX_HEIGHT_RATIO = 2.4f
    }
}
