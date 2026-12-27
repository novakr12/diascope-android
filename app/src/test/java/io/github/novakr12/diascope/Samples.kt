package io.github.novakr12.diascope

import java.util.Random

val SAMPLE_SIZES = listOf(4000 to 3000, 3000 to 4000, 1920 to 1080, 0 to 0, 9000 to 900, 400 to 4000)

fun photosOf(times: List<Long>, sizeOf: (Int) -> Pair<Int, Int> = { 4000 to 3000 }): Photos {
    val photos = PhotosBuilder()
    times.forEachIndexed { index, time ->
        val (width, height) = sizeOf(index)
        photos.add(index + 1L, time, 1, width, height, NOT_A_VIDEO)
    }
    return photos.build()
}

fun library(count: Int, seed: Long = 7): Photos {
    val random = Random(seed)
    var time = 20_000 * SECONDS_PER_DAY
    val times = List(count) {
        time -= when (random.nextInt(9)) {
            0 -> 40 * SECONDS_PER_DAY
            1, 2 -> SECONDS_PER_DAY
            else -> 60
        }
        time
    }
    val sizes = List(count) { SAMPLE_SIZES[random.nextInt(SAMPLE_SIZES.size)] }
    return photosOf(times, sizes::get)
}
