package io.github.novakr12.diascope

private const val OPEN_LEVELS = 2

class Folder(val path: String, val name: String, val count: Int)

data class FolderRow(
    val path: String,
    val name: String,
    val count: Int,
    val depth: Int,
    val hasChildren: Boolean,
    val isOpen: Boolean,
)

class FolderTree(entries: List<Folder>, rootName: String) {
    private val folders: List<Folder>
    private val children: Array<MutableList<Int>>
    private val opened = HashMap<String, Boolean>()

    init {
        val below = entries.filter { it.path.isNotEmpty() }
        val positions = HashMap<String, Int>()
        below.forEachIndexed { index, folder -> positions[folder.path] = index + 1 }
        children = Array(below.size + 1) { ArrayList(0) }
        below.forEachIndexed { index, folder ->
            children[positions[parentOf(folder.path)] ?: 0].add(index + 1)
        }
        val total = entries.find { it.path.isEmpty() }?.count
            ?: children[0].sumOf { below[it - 1].count }
        folders = listOf(Folder("", rootName, total)) + below
    }

    fun openTo(path: String) {
        var parent = path
        while (parent.isNotEmpty()) {
            parent = parentOf(parent)
            opened[parent] = true
        }
    }

    fun toggle(row: FolderRow) {
        opened[row.path] = !row.isOpen
    }

    fun rows(): List<FolderRow> {
        val rows = ArrayList<FolderRow>()
        val waiting = ArrayDeque<Pair<Int, Int>>()
        waiting.add(0 to 0)
        while (waiting.isNotEmpty()) {
            val (index, depth) = waiting.removeLast()
            val folder = folders[index]
            val hasChildren = children[index].isNotEmpty()
            val isOpen = hasChildren && opened[folder.path] ?: (depth < OPEN_LEVELS)
            rows += FolderRow(folder.path, oneLine(folder.name), folder.count, depth, hasChildren, isOpen)
            if (isOpen) children[index].asReversed().forEach { waiting.add(it to depth + 1) }
        }
        return rows
    }
}

private fun parentOf(path: String) = path.substringBeforeLast('/', "")
