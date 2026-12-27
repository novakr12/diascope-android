package io.github.novakr12.diascope

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.cert.CertificateException

private const val CHANGES_PAUSE = 1_500L
private const val COMPUTER_PAUSE = 45_000L
private const val SETTINGS = "settings"
private const val COMPUTER = "computer"
private const val PLACE = "place"

enum class Place { PHONE, COMPUTER }

enum class Problem { NO_ANSWER, TOO_OLD, ODD_ANSWER, NO_PHOTOS, EXPIRED }

data class Listing(val query: Query, val photos: Photos)

data class ShelfState(
    val gallery: Gallery? = null,
    val query: Query = Query(),
    val listing: Listing? = null,
    val problem: Problem? = null,
) {
    val isLoading get() = gallery != null && listing?.query != query && problem == null
}

class Shelf {
    val state = MutableStateFlow(ShelfState())
    var anchor: Anchor? = null
    var job: Job? = null
}

class GalleryModel(private val app: Application) : ViewModel() {
    private val shelves = Place.entries.associateWith { Shelf() }
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val isVisible = MutableStateFlow(false)
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(isSelf: Boolean, uri: Uri?) {
            changes.trySend(Unit)
        }
    }

    val place = MutableStateFlow<Place?>(null)
    val access = MutableStateFlow(Access.NONE)
    var askedAddress: Address? = null
    var wasRefused = false

    init {
        for (collection in arrayOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            app.contentResolver.registerContentObserver(collection, true, observer)
        }
        viewModelScope.launch {
            for (change in changes) {
                isVisible.first { it }
                load(Place.PHONE).join()
                delay(CHANGES_PAUSE)
            }
        }
        viewModelScope.launch {
            combine(isVisible, place) { isVisible, place -> isVisible && place == Place.COMPUTER }.collectLatest { isShown ->
                while (isShown) {
                    delay(COMPUTER_PAUSE)
                    if (shelf(Place.COMPUTER).job?.isActive != true) load(Place.COMPUTER)
                }
            }
        }
        viewModelScope.launch(Dispatchers.Main) {
            val settings = withContext(disk) { settings().all }
            if (place.value == null) {
                place.value = Place.entries.find { it.name == settings[PLACE] } ?: Place.PHONE
            }
            if (address == null) (settings[COMPUTER] as? String)?.let(::parseAddress)?.let(::useComputer)
        }
    }

    override fun onCleared() = app.contentResolver.unregisterContentObserver(observer)

    fun shelf(place: Place) = shelves.getValue(place)

    val address get() = (shelf(Place.COMPUTER).state.value.gallery as? ComputerGallery)?.address

    fun appeared(access: Access) {
        val isChanged = access != this.access.value
        this.access.value = access
        isVisible.value = true
        val phone = shelf(Place.PHONE).state
        if (access == Access.NONE) {
            phone.value = ShelfState(query = phone.value.query)
        } else if (isChanged || access == Access.CHOSEN) {
            if (phone.value.gallery == null) phone.value = phone.value.copy(gallery = PhoneGallery(app.contentResolver))
            load(Place.PHONE)
        }
        if (place.value == Place.COMPUTER) load(Place.COMPUTER)
    }

    fun disappeared() {
        isVisible.value = false
    }

    fun choose(new: Place) {
        place.value = new
        if (new == Place.COMPUTER) load(new)
        viewModelScope.launch(disk) { settings().edit { putString(PLACE, new.name) } }
    }

    fun checkComputer() {
        val shelf = shelf(Place.COMPUTER)
        val isKnown = shelf.state.value.problem != null || shelf.job?.isActive == true
        if (place.value == Place.COMPUTER && !isKnown) load(Place.COMPUTER)
    }

    fun search(place: Place, query: Query) {
        val state = shelf(place).state
        if (state.value.query == query) return
        state.value = state.value.copy(query = query, problem = null)
        load(place)
    }

    fun connect(address: Address) {
        val old = this.address
        val isSameComputer = old.toString() == address.toString()
        val isKnown = address == old || isSameComputer && address.token.isEmpty()
        if (!isKnown) {
            if (!isSameComputer) forgetComputer()
            useComputer(address)
            viewModelScope.launch(disk) { settings().edit { putString(COMPUTER, address.saved) } }
        }
        choose(Place.COMPUTER)
    }

    fun forgetComputer() {
        val shelf = shelf(Place.COMPUTER)
        val old = shelf.state.value.gallery as? ComputerGallery ?: return
        shelf.job?.cancel()
        shelf.anchor = null
        shelf.state.value = ShelfState()
        viewModelScope.launch(disk) {
            settings().edit { remove(COMPUTER) }
            listFile(old).delete()
            old.forget()
        }
    }

    private fun useComputer(address: Address) {
        val state = shelf(Place.COMPUTER).state
        state.value = state.value.copy(gallery = ComputerGallery(app, address), problem = null)
        if (place.value == Place.COMPUTER) load(Place.COMPUTER)
    }

    private fun settings() = app.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)

    private fun listFile(gallery: Gallery): File {
        val name = (gallery as? ComputerGallery)?.address?.toString()?.replace(Regex("[^a-z0-9.-]"), "_") ?: "phone"
        return File(app.filesDir, "$name.list")
    }

    fun load(place: Place): Job {
        val shelf = shelf(place)
        val state = shelf.state
        shelf.job?.cancel()
        return viewModelScope.launch {
            val gallery = state.value.gallery ?: return@launch
            val query = state.value.query
            val isWhole = query == Query()
            var known = state.value.listing?.takeIf { it.query == query }?.photos
            if (known == null && isWhole) {
                known = withContext(disk) { readPhotos(listFile(gallery)) }
                if (known != null) state.value = state.value.copy(listing = Listing(query, known))
            }
            val problem = try {
                val photos = withContext(Dispatchers.IO) { gallery.list(query, known) }
                if (photos !== known) {
                    state.value = state.value.copy(listing = Listing(query, photos))
                    if (isWhole) withContext(disk) { runCatching { photos.writeTo(listFile(gallery)) } }
                }
                null
            } catch (problem: IOException) {
                describe(gallery, problem)
            } catch (_: SecurityException) {
                Problem.NO_PHOTOS
            }
            state.value = state.value.copy(problem = problem)
        }.also { shelf.job = it }
    }

    private fun describe(gallery: Gallery, problem: IOException) = when {
        gallery is PhoneGallery -> Problem.NO_PHOTOS
        problem is AnswerProblem && problem.code == HttpURLConnection.HTTP_NOT_FOUND -> Problem.TOO_OLD
        problem is AnswerProblem && problem.code == HttpURLConnection.HTTP_UNAUTHORIZED -> Problem.EXPIRED
        generateSequence<Throwable>(problem) { it.cause }.any { it is CertificateException } -> Problem.EXPIRED
        problem is AnswerProblem || problem is OddAnswer || problem is TooLarge -> Problem.ODD_ANSWER
        else -> Problem.NO_ANSWER
    }
}
