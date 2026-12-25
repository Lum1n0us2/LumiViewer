package io.github.lumi.viewer

import kotlin.random.Random

internal enum class ImageOrder {
    RANDOM, ASCENDING, DESCENDING, ASK,
    MODIFIED_ASCENDING, MODIFIED_DESCENDING,
    SIZE_ASCENDING, SIZE_DESCENDING,
    EXTENSION_ASCENDING, EXTENSION_DESCENDING
}

// Both sources arrive in natural reading order. A stable sort preserves that
// order for tied values, including unknown values at the end in either direction.
internal fun <T> ImageOrder.sortedIndices(
    items: List<T>,
    name: (T) -> String,
    modified: (T) -> Long?,
    size: (T) -> Long?
): IntArray? {
    fun <K : Comparable<K>> sorted(descending: Boolean, key: (T) -> K?): IntArray {
        val keys = items.map(key)
        val values = if (descending) reverseOrder<K>() else naturalOrder<K>()
        val comparator = nullsLast(values)
        return items.indices.sortedWith { a, b -> comparator.compare(keys[a], keys[b]) }.toIntArray()
    }
    return when (this) {
        ImageOrder.MODIFIED_ASCENDING, ImageOrder.MODIFIED_DESCENDING ->
            sorted(this == ImageOrder.MODIFIED_DESCENDING) { modified(it)?.takeIf { time -> time > 0 } }
        ImageOrder.SIZE_ASCENDING, ImageOrder.SIZE_DESCENDING ->
            sorted(this == ImageOrder.SIZE_DESCENDING) { size(it)?.takeIf { bytes -> bytes >= 0 } }
        ImageOrder.EXTENSION_ASCENDING, ImageOrder.EXTENSION_DESCENDING ->
            sorted(this == ImageOrder.EXTENSION_DESCENDING) {
                name(it).substringAfterLast('.', "").lowercase().takeIf(String::isNotBlank)
            }
        else -> null
    }
}

private fun IntArray.inverse(): IntArray {
    val positions = IntArray(size)
    forEachIndexed { position, source -> positions[source] = position }
    return positions
}

// Publish both directions together after the worker finishes. Only metadata
// sorts need tables that grow with the size of the entire book.
internal class ImageSequence(
    private val count: Int,
    private val order: ImageOrder,
    seed: Long,
    selected: Int?,
    private val sorted: IntArray?
) {
    private val shuffle = if (order == ImageOrder.RANDOM) ShuffledPages(count, seed, selected) else null
    private val positions = sorted?.inverse()

    fun sourceIndex(index: Int): Int = when (order) {
        ImageOrder.DESCENDING -> count - 1 - index
        ImageOrder.RANDOM -> checkNotNull(shuffle)[index]
        else -> sorted?.get(index) ?: index
    }

    // Shuffle ignores reading history, but explicit bookmarks still target a page.
    fun initialIndex(source: Int) = if (order == ImageOrder.RANDOM) 0 else displayIndex(source)

    fun displayIndex(source: Int): Int = when (order) {
        ImageOrder.DESCENDING -> count - 1 - source
        ImageOrder.RANDOM -> checkNotNull(shuffle).indexOf(source)
        else -> positions?.get(source) ?: source
    }
}

// Shuffle the whole book for ordinary files. For very large PDFs, interleave
// shuffled groups instead, bounding the extra memory regardless of page count.
internal class ShuffledPages(private val count: Int, seed: Long, private val selected: Int?) {
    private val random = Random(seed)
    private val groupSize = minOf(count, 65_536)
    private val fullGroups = count / groupSize
    private fun permutation(size: Int) = IntArray(size) { it }.apply { shuffle(random) }
    private val groups = permutation(fullGroups)
    private val pages = permutation(groupSize)
    private val tail = permutation(count % groupSize)
    private val groupPositions = groups.inverse()
    private val pagePositions = pages.inverse()
    private val tailPositions = tail.inverse()
    // An incomplete last group must have a chance to appear at the start, too.
    private val start = if (tail.isEmpty()) 0 else random.nextInt(count)
    private val first = pageAt(0)

    private fun pageAt(index: Int): Int {
        val slot = ((start.toLong() + index) % count).toInt()
        val group = slot / groupSize
        val position = slot % groupSize
        return if (group < fullGroups) pages[position] * fullGroups + groups[group]
            else fullGroups * groupSize + tail[position]
    }

    // Swapping the first and selected images is its own inverse.
    private fun swapSelected(page: Int): Int = when {
        selected == null -> page
        page == first -> selected
        page == selected -> first
        else -> page
    }

    operator fun get(index: Int) = swapSelected(pageAt(index))

    fun indexOf(source: Int): Int {
        val page = swapSelected(source)
        val complete = fullGroups * groupSize
        val slot = if (page < complete) {
            groupPositions[page % fullGroups] * groupSize + pagePositions[page / fullGroups]
        } else complete + tailPositions[page - complete]
        val index = slot - start
        return if (index < 0) index + count else index
    }
}
