package io.github.novakr12.diascope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

private fun treeOf(vararg folders: Pair<String, Int>) = FolderTree(
    folders.map { (path, count) -> Folder(path, path.substringAfterLast('/').uppercase(), count) },
    "All",
)

private fun shown(tree: FolderTree) = tree.rows().map { it.depth to it.path }

class FolderTreeTest {
    @Test
    fun childrenNestUnderTheirParentAndTwoLevelsStartOpen() {
        val tree = treeOf("" to 5, "a" to 2, "a/b" to 1, "a/b/c" to 0)
        assertEquals(listOf(0 to "", 1 to "a", 2 to "a/b"), shown(tree))
        val rows = tree.rows()
        assertEquals(listOf(true to true, true to true, true to false), rows.map { it.hasChildren to it.isOpen })
        assertEquals("B", rows[2].name)
    }

    @Test
    fun folderBetweenParentAndChildrenDoesNotPartThem() {
        val tree = treeOf("a" to 3, "a b" to 1, "a/c" to 2)
        assertEquals(listOf(0 to "", 1 to "a", 2 to "a/c", 1 to "a b"), shown(tree))
    }

    @Test
    fun orphansAreListedBelowTheRoot() {
        val tree = treeOf("x/y/z" to 4, "plain" to 1)
        assertEquals(listOf(0 to "", 1 to "x/y/z", 1 to "plain"), shown(tree))
    }

    @Test
    fun rootIsNamedAllAndCountsItsFolders() {
        val withTotal = treeOf("" to 1234, "a" to 2).rows()
        assertEquals("All", withTotal[0].name)
        assertEquals(1234, withTotal[0].count)
        val withoutTotal = treeOf("a" to 2, "a/b" to 10, "c" to 3).rows()
        assertEquals(5, withoutTotal[0].count)
    }

    @Test
    fun emptyFolderListLeavesOnlyTheClosedRoot() {
        val tree = treeOf()
        assertEquals(listOf(0 to ""), shown(tree))
        val rows = tree.rows()
        assertEquals(1, rows.size)
        assertEquals(0, rows[0].count)
        assertFalse(rows[0].isOpen)
    }

    @Test
    fun togglingARowOpensOrClosesItsChildren() {
        val tree = treeOf("a" to 9, "a/b" to 9, "a/b/c" to 9, "d" to 1, "d/e" to 1)
        tree.toggle(tree.rows().first { it.path == "a/b" })
        tree.toggle(tree.rows().first { it.path == "d" })
        assertEquals(listOf(0 to "", 1 to "a", 2 to "a/b", 3 to "a/b/c", 1 to "d"), shown(tree))
        tree.toggle(tree.rows().first { it.path.isEmpty() })
        assertEquals(listOf(0 to ""), shown(tree))
    }

    @Test
    fun openToOpensEveryAncestorOfThePath() {
        val tree = treeOf("a" to 0, "a/b" to 0, "a/b/c" to 0, "a/b/c/d" to 0)
        tree.toggle(tree.rows().first { it.path == "a" })
        tree.toggle(tree.rows().first { it.path.isEmpty() })
        tree.openTo("a/b/c")
        assertEquals(listOf(0 to "", 1 to "a", 2 to "a/b", 3 to "a/b/c"), shown(tree))
    }

    @Test
    fun veryDeepChainIsListedWithoutStackOverflow() {
        val paths = ArrayList<String>()
        var path = ""
        repeat(5000) {
            path = if (path.isEmpty()) "a" else "$path/a"
            paths += path
        }
        val tree = treeOf(*paths.map { it to 0 }.toTypedArray())
        tree.openTo(paths.last())
        val rows = tree.rows()
        assertEquals(5001, rows.size)
        assertEquals(paths.last(), rows.last().path)
        assertEquals(5000, rows.last().depth)
    }

    @Test
    fun lineBreakInFolderNameBecomesSpace() {
        val rows = treeOf("a\nb" to 1).rows()
        assertEquals("A B", rows[1].name)
    }
}
