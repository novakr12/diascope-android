package io.github.novakr12.diascope

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.IntentCompat
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowPopupMenu
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

private class PaintedGallery(private val photos: Photos, private val found: Photos = photosOf(emptyList())) : Gallery {
    val pictures = CopyOnWriteArrayList<Bitmap>()
    @Volatile var isOff = false
    @Volatile var unshareable: Set<Long>? = null

    override fun list(query: Query, known: Photos?) =
        if (query.search.isEmpty()) photos else found

    override fun folders() = listOf(
        Folder("", "", 1_240),
        Folder("2026", "2026", 820),
        Folder("2026/Summer at the lake", "Summer at the lake", 318),
        Folder("2025", "2025", 420),
    )

    override fun thumbnail(photo: Photo, width: Int, height: Int, signal: CancellationSignal) =
        picture(width, height, photo.id.toInt())

    override fun picture(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap {
        if (isOff) throw IOException()
        return picture(width, width * photo.height / photo.width, photo.id.toInt()).also(pictures::add)
    }

    override fun original(photo: Photo, signal: CancellationSignal): ParcelFileDescriptor = throw IOException()
    override fun details(photo: Photo) =
        Details("IMG_0012.jpg", "DCIM/Camera/IMG_0012.jpg", 3_400_000, photo.width, photo.height, "Fuji X-T5", iso = 200)

    override fun video(photo: Photo): Pair<Uri, Map<String, String>> = Uri.EMPTY to emptyMap()
    override fun share(photo: Photo, signal: CancellationSignal, together: List<Photo>): SharedFile {
        if (photo.id in (unshareable ?: throw IOException())) throw IOException()
        return SharedFile(Uri.parse("content://shared/${photo.id}"), "image/jpeg")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ScreenTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val computers = mutableListOf<FakeComputer>()
    private val screens = mutableListOf<ActivityController<MainActivity>>()
    private lateinit var phone: FakePhone

    private val holiday = photosOf(List(400) { 1_798_300_000L - it * it * 700L }) { index ->
        listOf(4000 to 3000, 3000 to 4000, 1920 to 1080, 4000 to 3000, 3000 to 3000)[index * 7 % 5]
    }

    @Before
    fun preparePhone() {
        phone = fakePhone()
    }

    @After
    fun stop() {
        screens.forEach { it.pause().stop().destroy() }
        computers.forEach(FakeComputer::close)
    }

    private fun allow(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    private fun allowAll() = allow(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)

    private fun open(intent: Intent = Intent(app, MainActivity::class.java), saved: Bundle? = null): MainActivity {
        val screen = Robolectric.buildActivity(MainActivity::class.java, intent)
        screens += screen
        if (saved == null) screen.setup() else screen.setup(saved)
        val activity = screen.get()
        waitFor("place") { activity.model.place.value != null }
        return activity
    }

    private val MainActivity.model get() = ViewModelProvider(this)[GalleryModel::class.java]
    private val MainActivity.grid get() = findViewById<TimelineView>(R.id.grid)

    private fun MainActivity.text(id: Int) = findViewById<TextView>(id).takeIf(View::isShown)?.text?.toString()

    private fun MainActivity.press(id: Int) {
        findViewById<View>(id).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun openWith(photos: Photos = holiday, gallery: Gallery = PaintedGallery(photos)): MainActivity {
        allowAll()
        val activity = open()
        activity.model.choose(Place.PHONE)
        activity.model.shelf(Place.PHONE).state.value = ShelfState(gallery = gallery)
        activity.model.load(Place.PHONE)
        waitFor("photos") { activity.grid.photos === photos }
        settle(activity)
        return activity
    }

    private fun MainActivity.search(text: String) {
        press(R.id.search)
        findViewById<EditText>(R.id.searchInput).setText(text)
        waitFor("matches") { grid.photos === matches }
    }

    private val matches = photosOf(List(3) { 1_749_771_000L - it })

    private fun openSearchable() = openWith(holiday, PaintedGallery(holiday, matches))

    private fun MainActivity.sharedIds(): List<String?> {
        val chooser = checkNotNull(shadowOf(this).nextStartedActivity)
        val sent = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        val uris = if (sent.action == Intent.ACTION_SEND) listOf(IntentCompat.getParcelableExtra(sent, Intent.EXTRA_STREAM, Uri::class.java))
        else IntentCompat.getParcelableArrayListExtra(sent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        return uris.map { it?.lastPathSegment }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            assertTrue("no $what", System.currentTimeMillis() < end)
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        }
    }

    private fun settle(activity: MainActivity) {
        repeat(40) {
            draw(activity.window.decorView)
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        }
    }

    private fun draw(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun keep(name: String, view: View) {
        val folder = System.getenv("DIASCOPE_SHOTS") ?: return
        File(folder, "$name.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun MainActivity.keep(name: String) = keep(name, window.decorView)

    private fun cutTexts(view: View): List<String> = when {
        !view.isShown -> emptyList()
        view is ViewGroup -> (0 until view.childCount).flatMap { cutTexts(view.getChildAt(it)) }
        view is TextView && view !is EditText && view.text.isNotEmpty() && isCut(view) -> listOf(view.text.toString())
        else -> emptyList()
    }

    private fun isCut(view: TextView): Boolean {
        val layout = view.layout ?: return false
        val room = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
        return layout.height > room || (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }
    }

    private fun linkTo(address: String) =
        Intent(Intent.ACTION_VIEW, Uri.parse("diascope://open?address=${Uri.encode(address)}"), app, MainActivity::class.java)

    private fun shownDialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun AlertDialog.message() = findViewById<TextView>(android.R.id.message).text.toString()

    private fun computer(answer: (Question) -> Answer) = FakeComputer(answer).also(computers::add)

    private fun sharingComputer() = computer { question ->
        when {
            question.path.startsWith("/api/timeline") ->
                Answer("""{"items":[["00000000000000aa",1749771000,1,4000,3000,-1],["00000000000000bb",1749770000,1,3000,4000,-1]]}""")
            question.path.startsWith("/api/thumb") -> Answer(jpeg(480, 360), "image/jpeg")
            else -> Answer(code = 404)
        }
    }

    @Test
    fun withoutPermissionItExplainsItselfAndTheComputerStillWorks() {
        val activity = open()
        assertEquals("See the photos on this phone", activity.text(R.id.messageTitle))
        assertEquals("Allow", activity.text(R.id.messageButton))
        activity.keep("access-light")
        activity.press(R.id.computer)
        waitFor("connect form") { activity.text(R.id.messageTitle) == "See the photos on your computer" }
        activity.keep("connect-light")
        val computer = sharingComputer()
        activity.findViewById<EditText>(R.id.addressInput).setText(computer.address.toString())
        activity.press(R.id.messageButton)
        waitFor("photos") { activity.grid.photos?.size == 2 }
        assertNull(activity.text(R.id.messageTitle))
    }

    @Test
    @Suppress("DEPRECATION")
    fun afterARefusalItOffersTheSettings() {
        val activity = open()
        activity.press(R.id.messageButton)
        val request = shadowOf(activity).lastRequestedPermission
        assertEquals(photoPermissions.toList(), request.requestedPermissions.toList())
        val refused = IntArray(photoPermissions.size) { PackageManager.PERMISSION_DENIED }
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, refused)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Open settings", activity.text(R.id.messageButton))
        activity.press(R.id.messageButton)
        assertEquals("package:${app.packageName}", shadowOf(activity).nextStartedActivityForResult.intent.dataString)
    }

    @Test
    fun chosenPhotosCanBeExtended() {
        allow(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        phone.rows = List(5) { phoneRow(it + 1L, 1_749_771_000_000 - it) }
        val activity = open()
        waitFor("photos") { activity.grid.photos?.size == 5 }
        assertEquals("You see only the photos you chose.", activity.text(R.id.noticeText))
        activity.press(R.id.noticeButton)
        assertEquals(photoPermissions.toList(), shadowOf(activity).lastRequestedPermission.requestedPermissions.toList())
        settle(activity)
        activity.keep("chosen-light")
    }

    @Test
    fun anEmptyPhoneAndABrokenAnswerSayWhatHappened() {
        allowAll()
        val activity = open()
        waitFor("empty message") { activity.text(R.id.messageTitle) == "No photos yet" }
        phone.rows = null
        activity.model.shelf(Place.PHONE).state.value = ShelfState(gallery = PhoneGallery(app.contentResolver))
        File(app.filesDir, "phone.list").delete()
        activity.model.load(Place.PHONE)
        waitFor("problem") { activity.text(R.id.messageTitle) == "Could not read your photos" }
        phone.rows = listOf(phoneRow(1, 1_749_771_000_000))
        activity.press(R.id.messageButton)
        waitFor("photos") { activity.grid.photos?.size == 1 }
    }

    @Test
    fun aPublicAddressIsRefused() {
        val activity = open()
        activity.press(R.id.computer)
        activity.findViewById<EditText>(R.id.addressInput).setText("photos.example.com")
        activity.press(R.id.messageButton)
        assertTrue(activity.findViewById<View>(R.id.addressProblem).isShown)
        assertNull(activity.model.address)
        activity.keep("wrong-address-light")
    }

    @Test
    fun anEndedLinkSaysSoAndANewOneKeepsThePhotos() {
        var key = "first-key"
        val computer = computer { question ->
            when {
                question.token != key -> Answer(code = 401)
                question.path.startsWith("/api/thumb") -> Answer(jpeg(480, 360), "image/jpeg")
                question.headers["if-none-match"] == "\"a\"" -> Answer(code = 304)
                else -> Answer("""{"items":[["00000000000000aa",1749771000,1,4000,3000,-1]]}""".toByteArray(), headers = mapOf("ETag" to "\"a\""))
            }
        }
        val activity = open()
        val address = computer.address.copy(token = key)
        activity.model.connect(address)
        waitFor("photos") { activity.grid.photos?.size == 1 }

        activity.model.connect(computer.address)
        assertEquals(address, activity.model.address)

        key = "second-key"
        activity.model.load(Place.COMPUTER)
        val ended = "The link to localhost is no longer valid. Press Share there and scan the code again. You see the last list."
        waitFor("notice") { activity.text(R.id.noticeText) == ended }
        assertEquals("Scan QR code", activity.text(R.id.noticeButton))

        activity.model.connect(address.copy(token = key))
        assertEquals(1, activity.grid.photos?.size)
        waitFor("answer") { activity.text(R.id.noticeText) == null && computer.questions.last().token == key }
        assertEquals(1, activity.grid.photos?.size)
        assertEquals(activity.model.address, (activity.grid.gallery as ComputerGallery).address)
        waitFor("saved") {
            app.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("computer", "")!!.contains("token=second-key")
        }
    }

    @Test
    fun aComputerThatIsOffSaysSoAndKeepsTheLastList() {
        val computer = sharingComputer()
        val activity = open()
        activity.model.connect(computer.address)
        waitFor("photos") { activity.grid.photos?.size == 2 }
        computer.close()
        activity.model.load(Place.COMPUTER)
        waitFor("notice") { activity.text(R.id.noticeText) == "localhost does not answer. You see the last list." }
        assertEquals(2, activity.grid.photos?.size)

        activity.model.connect(Address("localhost", computer.address.port + 1))
        waitFor("problem") { activity.text(R.id.messageTitle) == "localhost does not answer" }
        assertEquals("Try again", activity.text(R.id.messageButton))
        assertEquals("Change address", activity.text(R.id.secondButton))
        activity.keep("no-answer-light")
    }

    @Test
    fun aComputerThatLeavesDuringScrollingIsNoticedAndItsPhotosReturn() {
        var isOn = true
        var thumbnails = 0
        val list = List(400) { """["%016x",${1_749_771_000 - it * 900},1,4000,3000,-1]""".format(it + 1) }
        val computer = computer { question ->
            when {
                !isOn -> Answer(ByteArray(0), length = 5)
                question.headers["if-none-match"] == "\"a\"" -> Answer(code = 304)
                question.path.startsWith("/api/timeline") ->
                    Answer("""{"items":[${list.joinToString(",")}]}""".toByteArray(), headers = mapOf("ETag" to "\"a\""))
                else -> Answer(jpeg(480, 360), "image/jpeg").also { thumbnails++ }
            }
        }
        val activity = open()
        activity.model.connect(computer.address)
        waitFor("photos") { activity.grid.photos?.size == 400 }
        settle(activity)
        isOn = false
        activity.grid.select(300)
        waitFor("notice") {
            settle(activity)
            activity.text(R.id.noticeText) == "localhost does not answer. You see the last list."
        }
        isOn = true
        thumbnails = 0
        activity.press(R.id.noticeButton)
        waitFor("thumbnails") {
            settle(activity)
            thumbnails > 0
        }
        assertNull(activity.text(R.id.noticeText))
    }

    @Test
    fun brokenThumbnailsDoNotReloadTheListInCircles() {
        val computer = computer { question ->
            if (question.path.startsWith("/api/timeline")) Answer("""{"items":[["00000000000000aa",1749771000,1,4000,3000,-1]]}""")
            else Answer(code = 404)
        }
        val activity = open()
        activity.model.connect(computer.address)
        waitFor("photos") { activity.grid.photos?.size == 1 }
        repeat(5) { settle(activity) }
        assertEquals(1, computer.questions.count { it.path.startsWith("/api/thumb") })
        assertEquals(2, computer.questions.count { it.path.startsWith("/api/timeline") })
        assertNull(activity.text(R.id.noticeText))
    }

    @Test
    fun twoQuickSwitchesEndWhereTheyStarted() {
        val activity = openWith()
        activity.grid.select(300)
        val anchor = checkNotNull(activity.grid.anchor)
        val other = PaintedGallery(library(20_000))
        activity.model.shelf(Place.COMPUTER).state.value =
            ShelfState(gallery = other, listing = Listing(Query(), other.list(Query(), null)))
        activity.press(R.id.computer)
        activity.press(R.id.phone)
        settle(activity)
        assertSame(holiday, activity.grid.photos)
        assertEquals(anchor.id, activity.grid.anchor?.id)
    }

    @Test
    fun anOldScreenThatEndsLateDoesNotSilenceTheNewOne() {
        val old = open()
        val new = open()
        val redraw = (app as DiascopeApp).thumbnails.onFinished
        screens.removeAt(screens.size - 2).pause().stop().destroy()
        assertTrue(old.isDestroyed && !new.isDestroyed)
        assertSame(redraw, (app as DiascopeApp).thumbnails.onFinished)
    }

    @Test
    fun aNewPhotoDoesNotRestartThePlayingVideo() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
        fun videos(count: Int) = PhotosBuilder().apply {
            for (id in 1L..count) add(id, 1_749_771_000 + id, 1, 1920, 1080, 60_000)
        }.build()
        val before = videos(3)
        val activity = openWith(before)
        activity.grid.onOpen(1)
        val holder = activity.findViewById<ViewGroup>(R.id.videoHolder)
        waitFor("video") { holder.childCount == 1 }
        val player = holder.getChildAt(0)
        val state = activity.model.shelf(Place.PHONE).state
        state.value = state.value.copy(listing = Listing(Query(), videos(4)))
        settle(activity)
        assertEquals(2, activity.findViewById<StageView>(R.id.stage).index)
        assertSame(player, holder.getChildAt(0))
    }

    @Test
    fun theSelectionFollowsItsPhotosWhenTheListChanges() {
        val photos = photosOf(List(8) { 1_749_771_000L - it * 60 })
        val gallery = PaintedGallery(photos).apply { unshareable = emptySet() }
        val activity = openWith(photos, gallery)
        activity.grid.toggleSelection(3)
        activity.grid.toggleSelection(5)
        val newer = PhotosBuilder().apply {
            add(99, 1_749_771_060, 1, 4000, 3000, NOT_A_VIDEO)
            for (index in 0 until 8) if (index != 5) add(index + 1L, photos.takenAt[index], 1, 4000, 3000, NOT_A_VIDEO)
        }.build()
        val state = activity.model.shelf(Place.PHONE).state
        state.value = state.value.copy(listing = Listing(Query(), newer))
        waitFor("new list") { activity.grid.photos === newer }
        assertEquals("1 selected", activity.text(R.id.selectionCount))
        activity.press(R.id.selectionShare)
        waitFor("share") { activity.grid.selectionCount == 0 }
        assertEquals(listOf("4"), activity.sharedIds())
    }

    @Test
    fun aShareThatFailsSaysSoAndKeepsTheSelection() {
        val gallery = PaintedGallery(holiday)
        val activity = openWith(holiday, gallery)
        activity.grid.toggleSelection(0)
        activity.press(R.id.selectionShare)
        waitFor("problem") { ShadowToast.getTextOfLatestToast() == "Could not get the file." }
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(1, activity.grid.selectionCount)

        gallery.unshareable = setOf(2)
        activity.grid.toggleSelection(1)
        activity.grid.toggleSelection(2)
        activity.press(R.id.selectionShare)
        waitFor("partial problem") { ShadowToast.getTextOfLatestToast() == "Could not get 1 of 3 files." }
        assertEquals(listOf("1", "3"), activity.sharedIds())
        assertEquals(3, activity.grid.selectionCount)
    }

    @Test
    fun changingTheComputerStopsCopyingFromTheOldOne() {
        val next = sharingComputer()
        for (isRemoving in listOf(false, true)) {
            val old = computer { question ->
                when {
                    question.path.startsWith("/api/timeline") ->
                        Answer("""{"items":[["00000000000000aa",1749771000,1,4000,3000,-1]]}""")
                    question.path.startsWith("/api/original") -> Answer(ByteArray(1), delay = 30_000)
                    question.path.startsWith("/api/thumb") -> Answer(jpeg(480, 360), "image/jpeg")
                    else -> Answer("{}")
                }
            }
            val activity = open()
            activity.model.connect(old.address)
            waitFor("photos") { activity.grid.photos?.size == 1 }
            activity.grid.toggleSelection(0)
            activity.press(R.id.selectionShare)
            waitFor("copying") { old.questions.any { it.path.startsWith("/api/original") } }
            if (isRemoving) {
                activity.press(R.id.folders)
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.changeComputer).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                shownDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                waitFor("removal") { activity.model.address == null }
                activity.model.connect(next.address)
            } else {
                screens.last().newIntent(linkTo(next.address.url))
                shownDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            waitFor("new photos") { activity.grid.photos?.size == 2 }
            waitFor("saved") {
                app.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("computer", "") == next.address.saved
            }
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun aSearchIsStillShownAfterASelection() {
        val activity = openSearchable()
        activity.search("beach")
        activity.grid.toggleSelection(1)
        assertFalse(activity.findViewById<View>(R.id.searchBar).isVisible)
        activity.press(R.id.selectionClose)
        assertTrue(activity.findViewById<View>(R.id.searchBar).isVisible)
        assertFalse(activity.findViewById<View>(R.id.normalBar).isVisible)
        activity.press(R.id.searchBack)
        waitFor("photos") { activity.grid.photos === holiday }
        assertTrue(activity.findViewById<View>(R.id.normalBar).isVisible)
    }

    @Test
    fun connectingEndsTheSearchOnThePhone() {
        val computer = sharingComputer()
        for (isSelecting in listOf(false, true)) {
            val activity = openSearchable()
            activity.search("beach")
            if (isSelecting) activity.grid.toggleSelection(1)
            screens.last().newIntent(linkTo(computer.address.url))
            shownDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            waitFor("computer") { activity.grid.photos?.size == 2 }
            assertEquals(Query(), activity.model.shelf(Place.PHONE).state.value.query)
            assertFalse(activity.findViewById<View>(R.id.searchBar).isVisible)
            assertEquals(0, activity.grid.selectionCount)
        }
    }

    @Test
    fun theAlbumNameStaysWithThePhone() {
        val activity = openWith()
        fun choose(position: Int) {
            activity.press(R.id.folders)
            val list = { ShadowDialog.getLatestDialog()?.findViewById<ViewGroup>(R.id.folderList) }
            waitFor("folders") { list()?.childCount == 4 }
            checkNotNull(list()).getChildAt(position).performClick()
            settle(activity)
        }
        choose(3)
        assertEquals("2025", activity.text(R.id.filtersText))
        activity.model.shelf(Place.COMPUTER).state.value = ShelfState(gallery = PaintedGallery(holiday))
        activity.press(R.id.computer)
        settle(activity)
        choose(2)
        assertEquals("Summer at the lake", activity.text(R.id.filtersText))
        activity.press(R.id.phone)
        assertEquals("2025", activity.text(R.id.filtersText))
    }

    @Test
    fun favoritesCanBeListedAndStayWhileTheyAreOpen() {
        val activity = openWith()
        fun toggleFavorites() {
            activity.press(R.id.filter)
            shadowOf(ShadowPopupMenu.getLatestPopupMenu()).onMenuItemClickListener
                .onMenuItemClick(ShadowPopupMenu.getLatestPopupMenu().menu.findItem(100))
            settle(activity)
        }
        toggleFavorites()
        assertEquals("Nothing found", activity.text(R.id.messageTitle))
        activity.press(R.id.messageButton)
        settle(activity)
        assertSame(holiday, activity.grid.photos)

        activity.grid.onOpen(5)
        settle(activity)
        activity.press(R.id.favorite)
        assertEquals(setOf("6"), activity.grid.starredIds)
        activity.onBackPressedDispatcher.onBackPressed()
        settle(activity)
        toggleFavorites()
        assertEquals(listOf(6L), activity.grid.photos?.ids?.toList())
        assertEquals("Favorites only", activity.text(R.id.filtersText))

        activity.grid.onOpen(0)
        settle(activity)
        activity.press(R.id.favorite)
        activity.model.load(Place.PHONE)
        settle(activity)
        assertTrue(activity.findViewById<View>(R.id.stage).isShown)
        activity.onBackPressedDispatcher.onBackPressed()
        settle(activity)
        assertEquals("Nothing found", activity.text(R.id.messageTitle))
        activity.onBackPressedDispatcher.onBackPressed()
        settle(activity)
        assertSame(holiday, activity.grid.photos)
    }

    @Test
    fun aPictureThatFailedLoadsWhenTheComputerAnswersAgain() {
        val gallery = PaintedGallery(holiday).apply { isOff = true }
        val activity = openWith(holiday, gallery)
        activity.grid.onOpen(5)
        settle(activity)
        assertEquals(0, gallery.pictures.size)
        val state = activity.model.shelf(Place.PHONE).state
        state.value = state.value.copy(problem = Problem.NO_ANSWER)
        settle(activity)
        gallery.isOff = false
        state.value = state.value.copy(problem = null)
        settle(activity)
        assertEquals(3, gallery.pictures.size)
    }

    private fun openVideo(): Pair<MainActivity, ViewGroup> {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
        val videos = PhotosBuilder().apply {
            for (id in 1L..3) add(id, 1_749_771_000 - id, 1, 1920, 1080, 60_000)
        }.build()
        val activity = openWith(videos)
        activity.grid.onOpen(1)
        return activity to activity.findViewById(R.id.videoHolder)
    }

    @Test
    fun playingAtOnceStartsOnlyOneVideo() {
        val (activity, holder) = openVideo()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals(0, holder.childCount)
        activity.press(R.id.play)
        settle(activity)
        assertEquals(1, holder.childCount)
    }

    @Test
    fun aVideoTakesTheAudioOnlyWhenItPlays() {
        val (activity, holder) = openVideo()
        waitFor("video") { holder.childCount == 1 }
        fun focusType() = ReflectionHelpers.getField<Int>(holder.getChildAt(holder.childCount - 1), "mAudioFocusType")
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, focusType())
        screens.last().pause().stop()
        settle(activity)
        screens.last().restart().start().resume()
        settle(activity)
        assertEquals(1, holder.childCount)
        assertEquals(AudioManager.AUDIOFOCUS_NONE, focusType())
        val audio = shadowOf(activity.getSystemService(AudioManager::class.java))
        assertNull(audio.lastAudioFocusRequest)
        activity.press(R.id.play)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, focusType())
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, audio.lastAudioFocusRequest.durationHint)
        screens.last().pause().stop()
        settle(activity)
        assertEquals(audio.lastAudioFocusRequest.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun aVideoThatIsNotReadyYetKeepsItsPosition() {
        allowAll()
        phone.rows = listOf(phoneRow(1, 1_749_771_000_000, type = 3))
        val activity = open()
        waitFor("video in the list") { activity.grid.photos?.size == 1 }
        activity.grid.onOpen(0)
        settle(activity)
        val saved = Bundle()
        screens.removeLast().saveInstanceState(saved).pause().stop().destroy()
        saved.putInt("videoPosition", 12_000)
        val next = open(saved = saved)
        waitFor("video") { next.findViewById<ViewGroup>(R.id.videoHolder)?.childCount == 1 }
        val savedAgain = Bundle()
        screens.last().pause().stop().saveInstanceState(savedAgain)
        assertEquals(12_000, savedAgain.getInt("videoPosition"))
    }

    @Test
    fun theOpenPhotoReturnsAlsoWhenTheListChangesMeanwhile() {
        allowAll()
        phone.rows = List(50) { phoneRow(it + 1L, 1_749_771_000_000 - it * 9_000_000L) }
        val activity = open()
        waitFor("photos") { activity.grid.photos?.size == 50 }
        activity.grid.onOpen(20)
        settle(activity)
        val saved = Bundle()
        screens.removeLast().saveInstanceState(saved).pause().stop().destroy()
        phone.rows = List(50) { phoneRow(it + 1L, 1_749_771_000_000 - it * 9_000_000L) } + phoneRow(99, 1_749_772_000_000)
        val next = open(saved = saved)
        waitFor("viewer") { next.findViewById<StageView>(R.id.stage)?.isShown == true }
        settle(next)
        assertEquals(51, next.grid.photos?.size)
        assertEquals(21, next.findViewById<StageView>(R.id.stage).index)
    }

    @Test
    fun anOpenPhotoFreesItsMemoryInTheBackgroundAndReturns() {
        val activity = openWith()
        val gallery = activity.grid.gallery as PaintedGallery
        activity.grid.onOpen(5)
        settle(activity)
        assertEquals(3, gallery.pictures.count { !it.isRecycled })
        screens.last().pause().stop()
        activity.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0, gallery.pictures.count { !it.isRecycled })
        screens.last().restart().start().resume()
        settle(activity)
        assertEquals(3, gallery.pictures.count { !it.isRecycled })
    }

    @Test
    fun aSearchOnTheComputerSurvivesARestart() {
        val computer = sharingComputer()
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putString("computer", computer.address.toString()).commit()
        open(saved = Bundle().apply {
            putString("place", "COMPUTER")
            putString("folder", "2026/Summer")
            putString("search", "lake")
        })
        waitFor("question") { computer.questions.isNotEmpty() }
        assertEquals("/api/timeline?folder=2026%2FSummer&q=lake", computer.questions[0].path)
    }

    @Test
    fun aSecondLinkReplacesTheFirstQuestion() {
        open(linkTo("192.168.1.5"))
        val first = shownDialog()
        screens.last().newIntent(linkTo("192.168.1.6"))
        assertFalse(first.isShowing)
        assertTrue(shownDialog().isShowing)
    }

    @Test
    fun anOldAndAStrangeComputerAreToldApart() {
        val activity = open()
        activity.model.connect(computer { Answer(code = 404) }.address)
        waitFor("old computer") { activity.text(R.id.messageTitle) == "The computer has an older Diascope" }
        activity.model.connect(computer { Answer("<html>") }.address)
        waitFor("strange answer") { activity.text(R.id.messageTitle) == "The answer makes no sense" }
    }

    @Test
    fun aSavedComputerIsShownAtTheNextStart() {
        val computer = sharingComputer()
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putString("computer", computer.address.toString())
            .putString("place", "COMPUTER")
            .commit()
        val activity = open()
        waitFor("photos") { activity.grid.photos?.size == 2 }
    }

    @Test
    fun aLinkAsksBeforeItSavesAnything() {
        val computer = sharingComputer()
        val activity = open(linkTo(computer.address.url))
        val question = shownDialog()
        assertTrue(question.isShowing)
        assertTrue(computer.questions.isEmpty())
        keep("question-light", checkNotNull(question.window).decorView)
        question.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(activity.model.address)
        assertTrue(computer.questions.isEmpty())

        screens.last().newIntent(linkTo(computer.address.url))
        shownDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("photos") { activity.grid.photos?.size == 2 }
        assertEquals(computer.address, activity.model.address)
    }

    @Test
    fun aLinkToThePublicInternetIsRefused() {
        for (address in listOf("http://photos.example.com", "https://192.168.1.20", "", "javascript:alert(1)")) {
            val activity = open(linkTo(address))
            assertEquals("This link does not lead to a computer in your own network.", shownDialog().message())
            assertNull(activity.model.address)
        }
    }

    @Test
    fun aSearchWithoutAMatchCanBeLeftWithBack() {
        val activity = openWith()
        activity.press(R.id.search)
        activity.findViewById<EditText>(R.id.searchInput).setText("  beach ")
        waitFor("empty search") { activity.text(R.id.messageText) == "No file name contains “beach”." }
        activity.keep("no-match-light")
        activity.onBackPressedDispatcher.onBackPressed()
        waitFor("photos") { activity.grid.isShown && activity.grid.photos === holiday }
        assertFalse(activity.findViewById<View>(R.id.searchBar).isVisible)
    }

    @Test
    fun newPhotosOnTheComputerAppearByThemselves() {
        var items = """["00000000000000aa",1749771000,1,4000,3000,-1]"""
        val computer = computer { question ->
            when {
                "q=beach" in question.path -> Answer("""{"items":[]}""")
                question.path.startsWith("/api/timeline") -> Answer("""{"items":[$items]}""")
                else -> Answer(jpeg(480, 360), "image/jpeg")
            }
        }
        val activity = open()
        activity.model.connect(computer.address)
        waitFor("photos") { activity.grid.photos?.size == 1 }
        items += """,["00000000000000bb",1749770000,1,3000,4000,-1]"""
        waitFor("end of the first answer") { activity.model.shelf(Place.COMPUTER).job?.isActive == false }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(46))
        waitFor("new photo") { activity.grid.photos?.size == 2 }

        activity.press(R.id.search)
        assertEquals("Search photos, cameras…", activity.findViewById<EditText>(R.id.searchInput).hint)
        activity.findViewById<EditText>(R.id.searchInput).setText("beach")
        waitFor("empty search") { activity.text(R.id.messageText) == "Nothing here matches “beach”." }

        val asked = computer.questions.size
        activity.model.disappeared()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(200))
        assertEquals(asked, computer.questions.size)
    }

    @Test
    fun arrowKeysAndEnterOpenAPhotoAndBackReturnsToIt() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val activity = openWith()
        fun type(code: Int) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            shadowOf(Looper.getMainLooper()).idle()
        }
        activity.grid.requestFocus()
        repeat(30) { type(KeyEvent.KEYCODE_DPAD_DOWN) }
        type(KeyEvent.KEYCODE_ENTER)
        settle(activity)
        val stage = activity.findViewById<StageView>(R.id.stage)
        assertTrue(stage.isShown)
        val opened = stage.index
        assertNotEquals(0, opened)
        activity.keep("viewer")
        type(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle(activity)
        assertEquals(opened + 1, stage.index)
        activity.onBackPressedDispatcher.onBackPressed()
        settle(activity)
        assertFalse(stage.isShown)
        assertTrue(activity.grid.placeOf(opened + 1, Rect()))
    }

    @Test
    fun screenReadersReachEveryPhoto() {
        val activity = openWith(photosOf(List(60) { 1_749_771_000L - it * 40_000 }))
        val grid = activity.grid
        val nodes = checkNotNull(grid.accessibilityNodeProvider)
        val heard = LinkedHashSet<String>()
        do {
            for (index in 0 until 60) {
                if (grid.placeOf(index, Rect())) heard += nodes.createAccessibilityNodeInfo(index)?.contentDescription.toString()
            }
        } while (grid.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        for (index in 0 until 60) {
            val label = "Photo, ${dateLabel(1_749_771_000L - index * 40_000)}"
            assertTrue(label, label in heard)
        }
    }

    @Test
    fun screenReadersAddToASelection() {
        val activity = openWith()
        val nodes = checkNotNull(activity.grid.accessibilityNodeProvider)
        val firstNode = checkNotNull(nodes.createAccessibilityNodeInfo(0))
        assertTrue(firstNode.isLongClickable)
        assertTrue(nodes.performAction(0, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        assertEquals(listOf(0), activity.grid.selectedSnapshot())
        assertTrue(nodes.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(0, 1), activity.grid.selectedSnapshot())
        assertTrue(checkNotNull(nodes.createAccessibilityNodeInfo(1)).isSelected)
        assertNull(activity.findViewById<View>(R.id.stage))
    }

    @Test
    fun keyboardCanStartAndExtendSelection() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val activity = openWith()
        fun type(code: Int, meta: Int = 0) {
            activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
            activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
            shadowOf(Looper.getMainLooper()).idle()
        }
        activity.grid.requestFocus()
        type(KeyEvent.KEYCODE_ENTER, KeyEvent.META_SHIFT_ON)
        assertEquals(listOf(0), activity.grid.selectedSnapshot())
        type(KeyEvent.KEYCODE_DPAD_RIGHT)
        type(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), activity.grid.selectedSnapshot())
        assertNull(activity.findViewById<View>(R.id.stage))
    }

    @Test
    fun whereYouWereSurvivesARestart() {
        allowAll()
        phone.rows = List(400) { phoneRow(it + 1L, 1_749_771_000_000 - it * 9_000_000L) }
        val activity = open()
        waitFor("photos") { activity.grid.photos?.size == 400 }
        activity.grid.select(200)
        val anchor = checkNotNull(activity.grid.anchor)
        val saved = Bundle()
        screens.removeLast().saveInstanceState(saved).pause().stop().destroy()
        val next = open(saved = saved)
        waitFor("photos") { next.grid.photos?.size == 400 }
        assertEquals(anchor.id, next.grid.anchor?.id)
    }

    @Test
    fun whereYouWereSurvivesNewPhotosAfterARestart() {
        allowAll()
        val old = List(400) { phoneRow(it + 1L, 1_749_771_000_000 - it * 9_000_000L) }
        phone.rows = old
        val activity = open()
        waitFor("photos") { activity.grid.photos?.size == 400 }
        activity.grid.select(200)
        val anchor = checkNotNull(activity.grid.anchor)
        waitFor("saved list") { File(app.filesDir, "phone.list").exists() }
        val saved = Bundle()
        screens.removeLast().saveInstanceState(saved).pause().stop().destroy()
        phone.rows = listOf(phoneRow(999, 1_749_772_000_000)) + old
        val next = open(saved = saved)
        waitFor("photos") { next.grid.photos?.size == 401 }
        assertEquals(anchor.id, next.grid.anchor?.id)
    }

    @Test
    fun textFitsOnASmallScreenWithLargeText() {
        val cut = mutableListOf<String>()
        RuntimeEnvironment.setQualifiers("w320dp-h560dp-xhdpi")
        RuntimeEnvironment.setFontScale(1.5f)
        val activity = open()
        fun check(what: String) = cutTexts(activity.window.decorView).mapTo(cut) { "$what: $it" }
        check("no permission")
        activity.keep("large-access")
        activity.press(R.id.computer)
        check("no computer")
        activity.keep("large-connect")
        activity.model.connect(computer { Answer(code = 404) }.address)
        waitFor("old computer") { activity.text(R.id.secondButton) != null }
        check("old computer")
        screens.removeLast().pause().stop().destroy()
        val photos = openWith()
        cutTexts(photos.window.decorView).mapTo(cut) { "photos: $it" }
        photos.keep("large-photos")
        val area = Rect()
        for (id in listOf(R.id.phone, R.id.computer, R.id.search, R.id.filter, R.id.folders, R.id.settings)) {
            val button = photos.findViewById<View>(id)
            val isWhole = button.getGlobalVisibleRect(area) && area.width() == button.width
            if (!isWhole) cut += "button ${button.contentDescription}"
        }
        photos.press(R.id.folders)
        waitFor("folders") { ShadowDialog.getLatestDialog()?.findViewById<ViewGroup>(R.id.folderList)?.childCount == 4 }
        val panel = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
        cutTexts(panel).mapTo(cut) { "folders: $it" }
        keep("large-folders", panel)
        assertEquals(emptyList<String>(), cut)
    }

    @Test
    fun mainScreensInTheDark() {
        RuntimeEnvironment.setQualifiers("+night")
        val activity = openWith()
        activity.keep("photos-dark")
        activity.press(R.id.computer)
        activity.keep("connect-dark")
        assertEquals("See the photos on your computer", activity.text(R.id.messageTitle))
    }

    @Test
    fun mainScreenInTheLight() {
        val activity = openWith()
        activity.keep("photos-light")
        activity.grid.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        settle(activity)
        activity.keep("photos-light-scrolled")
        assertTrue(checkNotNull(activity.grid.anchor).id > 1)
    }
}
