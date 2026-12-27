package io.github.novakr12.diascope

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SameEverywhereTest {
    private val cases = JSONObject(javaClass.getResource("/same_everywhere.json")!!.readText())

    private fun JSONArray.arrays() = List(length(), ::getJSONArray)

    private fun check(name: String, textOf: (JSONArray) -> String) = cases.getJSONArray(name).arrays().forEach {
        assertEquals("$it", it.getString(it.length() - 1), textOf(it))
    }

    private fun checkRows(name: String, check: (JSONObject, List<JSONArray>) -> Unit) = cases.getJSONArray(name).run {
        for (index in 0 until length()) getJSONObject(index).let { check(it, it.getJSONArray("rows").arrays()) }
    }

    @Test
    fun labelsAreTheSame() {
        for (case in cases.getJSONArray("dates").arrays()) {
            val takenAt = case.getLong(0)
            val labels = listOf(monthLabel(takenAt), dayLabel(takenAt), dateLabel(takenAt), fullDate(takenAt))
            assertEquals(List(4) { case.getString(it + 1) }, labels)
        }
        check("sizes") { sizeLabel(it.getLong(0)) }
        check("durations") { durationLabel(it.getInt(0)) }
        check("counts") { countLabel(it.getInt(0)) }
        check("resolutions") { resolutionLabel(it.getInt(0), it.getInt(1)) }
        check("cameras") { cameraName(it.getString(0), it.getString(1)) }
    }

    @Test
    fun foldersAreTheSame() = checkRows("folders") { case, rows ->
        val folders = case.getJSONArray("in").arrays().map { Folder(it.getString(0), it.getString(0), it.getInt(1)) }
        val shown = FolderTree(folders, "All").rows().map { Triple(it.depth, it.path, it.count) }
        assertEquals(rows.map { Triple(it.getInt(0), it.getString(1), it.getInt(2)) }, shown)
    }

    @Test
    fun rowsAreTheSame() = checkRows("rows") { case, rows ->
        val size = case.getJSONArray("size")
        val photos = PhotosBuilder()
        repeat(case.getInt("photos")) { photos.add(it + 1L, 1, 1, size.getInt(0), size.getInt(1), NOT_A_VIDEO) }
        val timeline = Timeline(photos.build(), case.getInt("width"), Spacing(density = 1f, textScale = 1f))
        assertEquals("$case", rows.map { it.getInt(0) }, List(timeline.rows) { timeline.rowEnd(it) - timeline.rowStart(it) })
        rows.forEachIndexed { row, wanted ->
            assertEquals("$case", wanted.getDouble(1), (timeline.rowBottom(row) - timeline.rowTop(row)).toDouble(), 1.5)
        }
    }
}
