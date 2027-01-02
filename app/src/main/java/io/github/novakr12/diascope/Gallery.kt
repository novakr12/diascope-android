package io.github.novakr12.diascope

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

enum class Kind { ALL, PHOTOS, VIDEOS }

data class Query(val folder: String = "", val search: String = "", val kind: Kind = Kind.ALL)

class Details(
    val name: String,
    val path: String,
    val size: Long,
    val width: Int,
    val height: Int,
    val camera: String = "",
    val lens: String = "",
    val focalLength: String = "",
    val aperture: String = "",
    val exposure: String = "",
    val iso: Int = 0,
)

class SharedFile(val uri: Uri, val type: String)

interface Gallery {
    fun list(query: Query, known: Photos?): Photos
    fun folders(): List<Folder>
    fun thumbnail(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap
    fun picture(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap
    fun original(photo: Photo, signal: CancellationSignal): ParcelFileDescriptor
    fun details(photo: Photo): Details
    fun video(photo: Photo): Pair<Uri, Map<String, String>>
    fun share(photo: Photo, signal: CancellationSignal, together: List<Photo> = emptyList()): SharedFile
}
