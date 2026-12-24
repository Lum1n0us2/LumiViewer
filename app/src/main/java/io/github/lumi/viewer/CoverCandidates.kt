package io.github.lumi.viewer

// Keep a few alternatives for damaged images without sorting an entire directory.
internal class CoverCandidates {
    private val first = ArrayList<LibraryEntry>(LIMIT)
    val images: List<LibraryEntry> get() = first

    fun accepts(name: String, format: String?): Boolean =
        format in imageExtensions && !name.startsWith('.') &&
            (first.size < LIMIT || compare(name, first.last().name) < 0)

    fun add(entry: LibraryEntry) {
        val index = first.indexOfFirst { compare(entry.name, it.name) < 0 }
        if (index < 0) first.add(entry) else first.add(index, entry)
        if (first.size > LIMIT) first.removeAt(LIMIT)
    }

    private fun compare(a: String, b: String): Int {
        val natural = comparePaths(a, b)
        return if (natural == 0) a.compareTo(b) else natural
    }

    private companion object {
        const val LIMIT = 4
    }
}
