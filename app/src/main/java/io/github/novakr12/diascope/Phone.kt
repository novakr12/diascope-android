package io.github.novakr12.diascope

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Point
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

enum class Access { NONE, CHOSEN, ALL }

val photoPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private val FILES: Uri = MediaStore.Files.getContentUri("external")
private const val TYPE = MediaStore.Files.FileColumns.MEDIA_TYPE
private const val IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
private const val VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
private const val TAKEN = MediaStore.Images.ImageColumns.DATE_TAKEN
private const val ORIENTATION = MediaStore.Images.ImageColumns.ORIENTATION
private const val DURATION = MediaStore.Video.VideoColumns.DURATION
private const val ALBUM = MediaStore.Images.ImageColumns.BUCKET_ID
private const val ALBUM_NAME = MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME

fun Context.photoAccess(): Access {
    fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    return when {
        photoPermissions.filter { it != Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED }.all(::has) -> Access.ALL
        photoPermissions.any(::has) -> Access.CHOSEN
        else -> Access.NONE
    }
}

class PhoneGallery(private val resolver: ContentResolver) : Gallery {
    override fun list(query: Query, known: Photos?): Photos {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            TYPE,
            TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            ORIENTATION,
            DURATION,
        )
        val zone = TimeZone.getDefault()
        return rows(query, columns) { cursor ->
            val photos = PhotosBuilder(cursor.count)
            while (cursor.moveToNext() && !photos.isFull) {
                val modified = cursor.getLong(3)
                val taken = cursor.getLong(2).takeIf { it > 0 } ?: (modified * 1_000)
                val isTurned = cursor.getInt(6) % 180 != 0
                photos.add(
                    id = cursor.getLong(0),
                    time = (taken + zone.getOffset(taken)) / 1_000,
                    version = modified,
                    width = cursor.getInt(if (isTurned) 5 else 4),
                    height = cursor.getInt(if (isTurned) 4 else 5),
                    duration = if (cursor.getInt(1) == VIDEO) maxOf(cursor.getInt(7), 0) else NOT_A_VIDEO,
                )
            }
            val found = photos.build()
            if (known != null && found.hasSamePhotosAs(known)) known else found
        }
    }

    override fun folders(): List<Folder> = rows(Query(), arrayOf(ALBUM, ALBUM_NAME)) { cursor ->
        val names = LinkedHashMap<String, String>()
        val counts = HashMap<String, Int>()
        while (cursor.moveToNext()) {
            val album = cursor.getString(0) ?: continue
            names.getOrPut(album) { cursor.getString(1) ?: "Phone" }
            counts[album] = (counts[album] ?: 0) + 1
        }
        listOf(Folder("", "", cursor.count)) + names.map { (album, name) -> Folder(album, name, counts[album] ?: 0) }
    }

    private fun <T> rows(query: Query, columns: Array<String>, read: (Cursor) -> T): T {
        val conditions = mutableListOf(
            when (query.kind) {
                Kind.ALL -> "$TYPE IN ($IMAGE, $VIDEO)"
                Kind.PHOTOS -> "$TYPE = $IMAGE"
                Kind.VIDEOS -> "$TYPE = $VIDEO"
            }
        )
        val values = mutableListOf<String>()
        if (query.folder.isNotEmpty()) {
            conditions += "$ALBUM = ?"
            values += query.folder
        }
        if (query.search.isNotEmpty()) {
            conditions += "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
            values += "%" + query.search.replace(Regex("[\\\\%_]")) { "\\" + it.value } + "%"
        }
        val cursor = resolver.query(
            FILES,
            columns,
            conditions.joinToString(" AND "),
            values.toTypedArray(),
            "${MediaStore.MediaColumns._ID} DESC",
        ) ?: throw IOException("Android did not return your photos")
        return cursor.use(read)
    }

    override fun thumbnail(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return decode(thumbnailSource(photo, width, height, signal), covering(width, height))
        }
        return oldThumbnail(photo) ?: throw IOException("Android has no thumbnail")
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun thumbnailSource(photo: Photo, width: Int, height: Int, signal: CancellationSignal) =
        ImageDecoder.createSource {
            val size = Bundle().apply { putParcelable(ContentResolver.EXTRA_SIZE, Point(width, height)) }
            resolver.openTypedAssetFile(uriOf(photo), "image/*", size, signal)
                ?: throw IOException("Android has no thumbnail")
        }

    @Suppress("DEPRECATION")
    private fun oldThumbnail(photo: Photo): Bitmap? {
        if (photo.isVideo) {
            val kind = MediaStore.Video.Thumbnails.MINI_KIND
            return MediaStore.Video.Thumbnails.getThumbnail(resolver, photo.id, kind, null)?.onScreen()
        }
        val kind = MediaStore.Images.Thumbnails.MINI_KIND
        val thumbnail = MediaStore.Images.Thumbnails.getThumbnail(resolver, photo.id, kind, null) ?: return null
        val degrees = resolver.query(uriOf(photo), arrayOf(ORIENTATION), null, null, null)
            ?.use { if (it.moveToFirst()) it.getInt(0) else 0 } ?: 0
        if (degrees == 0) return thumbnail.onScreen()
        val orientation = when (degrees) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            else -> ExifInterface.ORIENTATION_ROTATE_270
        }
        val matrix = uprightMatrix(orientation, thumbnail.width, thumbnail.height)
        return Bitmap.createBitmap(thumbnail, 0, 0, thumbnail.width, thumbnail.height, matrix, true).onScreen()
    }

    private fun Bitmap.onScreen(): Bitmap {
        val hardware = copy(Bitmap.Config.HARDWARE, false) ?: return this
        recycle()
        return hardware
    }

    override fun picture(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap = when {
        photo.isVideo -> thumbnail(photo, width, height, signal)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
            decode(ImageDecoder.createSource(resolver, uriOf(photo)), fitting(width, height))
        else -> original(photo, signal).use { decodeUpright(it.fileDescriptor, fitting(width, height)) }
    }

    override fun original(photo: Photo, signal: CancellationSignal): ParcelFileDescriptor =
        resolver.openFileDescriptor(uriOf(photo), "r", signal) ?: throw IOException("Cannot open the photo")

    override fun video(photo: Photo): Pair<Uri, Map<String, String>> = uriOf(photo) to emptyMap()

    override fun share(photo: Photo, signal: CancellationSignal, together: List<Photo>): SharedFile {
        val uri = uriOf(photo)
        return SharedFile(uri, resolver.getType(uri) ?: if (photo.isVideo) "video/*" else "image/*")
    }

    private fun uriOf(photo: Photo): Uri = ContentUris.withAppendedId(
        if (photo.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        photo.id,
    )

    override fun details(photo: Photo): Details {
        val hasFolders = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val columns = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            @Suppress("DEPRECATION")
            if (hasFolders) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA,
        )
        val cursor = resolver.query(uriOf(photo), columns, null, null, null) ?: throw IOException("No such photo")
        cursor.use {
            if (!it.moveToFirst()) throw IOException("No such photo")
            val name = it.getString(0).orEmpty()
            val place = it.getString(2).orEmpty()
            val path = if (hasFolders) place + name else place
            val exif = if (photo.isVideo) null else exifOf(photo)
            return Details(
                name = name,
                path = path,
                size = it.getLong(1),
                width = photo.width,
                height = photo.height,
                camera = cameraName(exif.text(ExifInterface.TAG_MAKE), exif.text(ExifInterface.TAG_MODEL)),
                focalLength = exif.number(ExifInterface.TAG_FOCAL_LENGTH) { "${it.short()} mm" },
                aperture = exif.number(ExifInterface.TAG_F_NUMBER) { "f/${it.short()}" },
                exposure = exif.number(ExifInterface.TAG_EXPOSURE_TIME) {
                    if (it < 0.3) "1/${(1 / it).roundToInt()} s" else "${it.short()} s"
                },
                iso = exif?.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0) ?: 0,
            )
        }
    }

    private fun exifOf(photo: Photo): ExifInterface? =
        runCatching { resolver.openInputStream(uriOf(photo))?.use(::ExifInterface) }.getOrNull()

    private fun ExifInterface?.text(tag: String) = this?.getAttribute(tag)?.trim().orEmpty()

    private fun ExifInterface?.number(tag: String, label: (Double) -> String): String {
        val value = this?.getAttributeDouble(tag, 0.0) ?: 0.0
        return if (value > 0) label(value) else ""
    }

    private fun Double.short() = "%.1f".format(Locale.ROOT, this).removeSuffix(".0")
}

fun cameraName(make: String, model: String) =
    if (model.startsWith(make, ignoreCase = true)) model else "$make $model".trim()
