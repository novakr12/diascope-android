package io.github.novakr12.diascope

import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.view.View
import android.view.ViewStub
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val SEARCH_WAIT = 200L
private const val SPINNER_WAIT = 400L
private const val SETTINGS = "settings"
private const val THEME = "theme"
private const val GRID_SIZE = "grid_size"
private const val THEME_SYSTEM = "system"
private const val THEME_DARK = "dark"
private const val THEME_LIGHT = "light"
private const val GRID_COMPACT = "compact"
private const val GRID_NORMAL = "normal"
private const val GRID_LARGE = "large"
private const val FAVORITES_ONLY_ID = 100

class MainActivity : ComponentActivity() {
    private val model: GalleryModel by viewModels {
        viewModelFactory { initializer { GalleryModel(application) } }
    }
    private val app get() = application as DiascopeApp
    private val settings get() = getSharedPreferences(SETTINGS, MODE_PRIVATE)

    private lateinit var main: View
    private lateinit var grid: TimelineView
    private lateinit var places: RadioGroup
    private lateinit var normalBar: View
    private lateinit var searchBar: View
    private lateinit var selectionBar: View
    private lateinit var selectionCount: TextView
    private lateinit var searchInput: EditText
    private lateinit var filterButton: ImageButton
    private lateinit var foldersButton: ImageButton
    private lateinit var notice: View
    private lateinit var filters: View
    private lateinit var messagePanel: View
    private lateinit var messageTitle: TextView
    private lateinit var messageText: TextView
    private lateinit var addressInput: EditText
    private lateinit var addressProblem: View
    private lateinit var messageButton: TextView
    private lateinit var secondButton: TextView
    private lateinit var spinner: View

    private val favorites by lazy { FavoritesStore(this) }
    private var viewer: Viewer? = null
    private var insets = Rect()
    private var shownPlace: Place? = null
    private var shownListing: Listing? = null
    private var shownPhotos: Photos? = null
    private var shownFavorites: Set<String>? = null
    private var favoritesOnly = false
    private var spinnerJob: Job? = null
    private var searchJob: Job? = null
    private var shareJob: Job? = null
    private var shareSignal = CancellationSignal()
    private var folderName = ""
    private var restored: Bundle? = null
    private var hadProblem = false
    private var question: AlertDialog? = null

    private val thumbnailFinished = { isBroken: Boolean ->
        grid.invalidate()
        viewer?.thumbnailLoaded()
        if (isBroken) model.checkComputer()
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val access = photoAccess()
        if (access == Access.NONE) model.wasRefused = !photoPermissions.any(::shouldShowRequestPermissionRationale)
        model.appeared(access)
        render()
    }

    private val qrScanner = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val text = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RESULT).orEmpty()
        val address = parseScannedAddress(text) ?: return@registerForActivityResult
        connect(address)
    }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                viewer?.isOpen == true -> viewer?.close()
                grid.selectionCount > 0 -> grid.clearSelection()
                searchBar.isVisible -> closeSearch()
                else -> showEverything()
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val night = when (newBase.getSharedPreferences(SETTINGS, MODE_PRIVATE).getString(THEME, THEME_SYSTEM)) {
            THEME_DARK -> Configuration.UI_MODE_NIGHT_YES
            THEME_LIGHT -> Configuration.UI_MODE_NIGHT_NO
            else -> return super.attachBaseContext(newBase)
        }
        val configuration = Configuration(newBase.resources.configuration)
        configuration.uiMode = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        useFullRefreshRate()
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        main = findViewById(R.id.main)
        grid = findViewById(R.id.grid)
        grid.setScale(gridScale(settings.getString(GRID_SIZE, GRID_NORMAL)))
        places = findViewById(R.id.places)
        normalBar = findViewById(R.id.normalBar)
        searchBar = findViewById(R.id.searchBar)
        selectionBar = findViewById(R.id.selectionBar)
        selectionCount = findViewById(R.id.selectionCount)
        searchInput = findViewById(R.id.searchInput)
        filterButton = findViewById(R.id.filter)
        foldersButton = findViewById(R.id.folders)
        notice = findViewById(R.id.notice)
        filters = findViewById(R.id.filters)
        messagePanel = findViewById(R.id.message)
        messageTitle = findViewById(R.id.messageTitle)
        messageText = findViewById(R.id.messageText)
        addressInput = findViewById(R.id.addressInput)
        addressProblem = findViewById(R.id.addressProblem)
        messageButton = findViewById(R.id.messageButton)
        secondButton = findViewById(R.id.secondButton)
        spinner = findViewById(R.id.spinner)

        grid.scope = lifecycleScope
        grid.thumbnails = app.thumbnails
        grid.starredIds = favorites.all()
        grid.onOpen = { openViewer(it, isAnimated = true) }
        grid.onShown = ::photosShown
        grid.onSelectionChanged = ::renderSelection
        findViewById<View>(R.id.selectionClose).setOnClickListener { grid.clearSelection() }
        findViewById<View>(R.id.selectionShare).setOnClickListener { shareSelected() }
        app.thumbnails.onFinished = thumbnailFinished
        restore(savedInstanceState)
        listen()
        applyInsets()
        onBackPressedDispatcher.addCallback(this, back)
        if (savedInstanceState == null) takeAddress(intent) else model.askedAddress?.let(::ask)
        lifecycleScope.launch {
            combine(
                model.place,
                model.access,
                model.shelf(Place.PHONE).state,
                model.shelf(Place.COMPUTER).state,
            ) { _, _, _, _ -> }.collect { render() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeAddress(intent)
    }

    override fun onStart() {
        super.onStart()
        model.appeared(photoAccess())
        viewer?.resume()
        reloadBrokenThumbnails()
    }

    override fun onStop() {
        super.onStop()
        model.disappeared()
        viewer?.pause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) viewer?.freeMemory()
    }

    override fun onDestroy() {
        super.onDestroy()
        keepAnchor()
        if (app.thumbnails.onFinished === thumbnailFinished) app.thumbnails.onFinished = {}
        viewer?.finish()
        stopSharing()
    }

    private fun reloadBrokenThumbnails() {
        app.thumbnails.forgetFailures()
        viewer?.loadMissing()
        grid.invalidate()
    }

    private fun applyInsets() {
        val root = findViewById<View>(R.id.root)
        val topBar = findViewById<View>(R.id.topBar)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, all ->
            val kinds = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val bars = all.getInsetsIgnoringVisibility(kinds)
            val keyboard = all.getInsets(WindowInsetsCompat.Type.ime()).bottom
            insets = Rect(bars.left, bars.top, bars.right, bars.bottom)
            topBar.updatePadding(bars.left, bars.top, bars.right)
            grid.updatePadding(left = bars.left, right = bars.right, bottom = maxOf(bars.bottom, keyboard))
            messagePanel.updatePadding(bars.left, 0, bars.right, maxOf(bars.bottom, keyboard))
            viewer?.applyInsets(insets.left, insets.top, insets.right, insets.bottom)
            all
        }
    }

    private fun listen() {
        places.setOnCheckedChangeListener { _, id ->
            val place = if (id == R.id.computer) Place.COMPUTER else Place.PHONE
            if (place != model.place.value) {
                closeSearch()
                keepAnchor()
                model.choose(place)
            }
        }
        findViewById<View>(R.id.search).setOnClickListener { openSearch() }
        findViewById<View>(R.id.searchBack).setOnClickListener { closeSearch() }
        findViewById<View>(R.id.searchClear).setOnClickListener {
            searchInput.text = null
            openSearch()
        }
        searchInput.doAfterTextChanged { text ->
            val place = model.place.value ?: return@doAfterTextChanged
            val query = model.shelf(place).state.value.query.copy(search = text.toString().trim())
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(SEARCH_WAIT)
                model.search(place, query)
            }
        }
        searchInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) hideKeyboard()
            false
        }
        filterButton.setOnClickListener { showKinds() }
        foldersButton.setOnClickListener { showFolders() }
        findViewById<View>(R.id.settings).setOnClickListener { showSettings() }
        findViewById<View>(R.id.filtersClear).setOnClickListener { showEverything() }
        addressInput.setOnEditorActionListener { _, _, _ ->
            connect()
            true
        }
        addressInput.doAfterTextChanged { addressProblem.isVisible = false }
    }

    private fun keepAnchor() {
        val photos = shownPhotos ?: return
        if (grid.photos === photos) shownPlace?.let { model.shelf(it).anchor = grid.anchor }
    }

    private fun render() {
        val place = model.place.value ?: return
        val state = model.shelf(place).state.value
        places.check(if (place == Place.COMPUTER) R.id.computer else R.id.phone)
        renderPhotos(place, state)
        renderFilters(place, state)
        val message = messageFor(place, state)
        renderMessage(message)
        renderNotice(place, state)
        renderSpinner(state.isLoading && message == null)
        val hasGallery = state.gallery != null
        for (button in arrayOf(R.id.search, R.id.filter, R.id.folders)) findViewById<View>(button).isVisible = hasGallery
        grid.isVisible = message == null
        updateBack()
        if (hadProblem && state.problem == null) reloadBrokenThumbnails()
        hadProblem = state.problem != null
    }

    private fun renderPhotos(place: Place, state: ShelfState) {
        val listing = state.listing
        val gallery = state.gallery
        if (listing == null || gallery == null) {
            if (place != shownPlace || gallery == null) grid.clear()
            shownPlace = place
            shownListing = null
            shownPhotos = null
            return
        }
        // While the viewer is open, a photo that just lost its star stays in the list.
        val starred = if (!favoritesOnly) null else shownFavorites.takeIf { viewer?.isOpen == true } ?: grid.starredIds
        if (place == shownPlace && listing == shownListing && gallery === grid.gallery && starred == shownFavorites) return
        val isSameList = place == shownPlace && listing.query == shownListing?.query &&
            (starred == null) == (shownFavorites == null)
        val anchor = if (place != shownPlace || shownListing == null) model.shelf(place).anchor else null
        val photos = if (starred == null) listing.photos else listing.photos.filterByIds(starred)
        grid.show(gallery, photos, isSameList, anchor)
        shownPlace = place
        shownListing = listing
        shownPhotos = photos
        shownFavorites = starred
    }

    private fun renderFilters(place: Place, state: ShelfState) {
        val query = state.query
        val kind = when (query.kind) {
            Kind.ALL -> null
            Kind.PHOTOS -> getString(R.string.photos)
            Kind.VIDEOS -> getString(R.string.videos)
        }
        val folder = query.folder.takeIf { it.isNotEmpty() }?.let {
            if (place == Place.COMPUTER) oneLine(it.substringAfterLast('/')) else folderName
        }
        val favorite = if (favoritesOnly && state.gallery != null) getString(R.string.favorites_only) else null
        val parts = listOfNotNull(folder, kind, favorite)
        filters.isVisible = parts.isNotEmpty()
        findViewById<TextView>(R.id.filtersText).text = parts.joinToString(" · ")
        filterButton.isActivated = kind != null || favorite != null
        foldersButton.isActivated = folder != null
    }

    private class Message(
        val title: String,
        val text: String,
        val button: Int = 0,
        val onButton: () -> Unit = {},
        val second: Int = 0,
        val onSecond: () -> Unit = {},
        val asksAddress: Boolean = false,
    )

    private fun messageFor(place: Place, state: ShelfState): Message? {
        if (state.gallery == null) return if (place == Place.PHONE) accessMessage() else connectMessage()
        val photos = state.listing?.takeIf { it.query == state.query }?.photos
        if (photos != null && photos.size > 0) {
            if (!favoritesOnly || shownPhotos?.size != 0) return null
            return Message(getString(R.string.no_match_title), getString(R.string.no_favorites), R.string.show_all, ::showEverything)
        }
        if (photos != null && state.problem == null) return emptyMessage(place, state.query)
        val problem = state.problem ?: return null
        val name = model.address?.host.orEmpty()
        val title = when (problem) {
            Problem.NO_ANSWER -> getString(R.string.no_answer_title, name)
            Problem.TOO_OLD -> getString(R.string.too_old_title)
            Problem.ODD_ANSWER -> getString(R.string.odd_answer_title)
            Problem.NO_PHOTOS -> getString(R.string.no_list_title)
            Problem.EXPIRED -> getString(R.string.problem_expired_title)
        }
        val text = when (problem) {
            Problem.NO_ANSWER -> R.string.no_answer_text
            Problem.TOO_OLD -> R.string.too_old_text
            Problem.ODD_ANSWER -> R.string.odd_answer_text
            Problem.NO_PHOTOS -> R.string.no_list_text
            Problem.EXPIRED -> R.string.problem_expired
        }
        if (problem == Problem.EXPIRED) {
            return Message(
                title,
                getString(text),
                R.string.scan_qr,
                ::openScanner,
                R.string.change_address,
                ::changeComputer,
            )
        }
        return Message(
            title,
            getString(text),
            R.string.try_again,
            { model.load(place) },
            if (place == Place.COMPUTER) R.string.change_address else 0,
            ::changeComputer,
        )
    }

    private fun accessMessage() = if (model.wasRefused) {
        Message(getString(R.string.access_title), getString(R.string.access_refused), R.string.open_settings, ::openSettings)
    } else {
        Message(getString(R.string.access_title), getString(R.string.access_text), R.string.allow, ::askPermission)
    }

    private fun connectMessage() = Message(
        getString(R.string.connect_title),
        getString(R.string.connect_text),
        R.string.connect,
        ::connect,
        R.string.scan_qr,
        ::openScanner,
        asksAddress = true,
    )

    private fun emptyMessage(place: Place, query: Query) = when {
        query.search.isNotEmpty() -> {
            val text = if (place == Place.PHONE) R.string.no_match_phone else R.string.no_match_computer
            Message(getString(R.string.no_match_title), getString(text, query.search))
        }
        query != Query() ->
            Message(getString(R.string.no_match_title), getString(R.string.empty_filter), R.string.show_all, ::showEverything)
        place == Place.PHONE -> Message(getString(R.string.empty_title), getString(R.string.empty_phone))
        else -> Message(getString(R.string.empty_title), getString(R.string.empty_computer))
    }

    private fun renderMessage(message: Message?) {
        messagePanel.isVisible = message != null
        if (message == null) return
        messageTitle.text = message.title
        messageText.text = message.text
        addressInput.isVisible = message.asksAddress
        if (!message.asksAddress) addressProblem.isVisible = false
        messageButton.isVisible = message.button != 0
        if (message.button != 0) messageButton.setText(message.button)
        messageButton.setOnClickListener { message.onButton() }
        secondButton.isVisible = message.second != 0
        if (message.second != 0) secondButton.setText(message.second)
        secondButton.setOnClickListener { message.onSecond() }
    }

    private fun renderNotice(place: Place, state: ShelfState) {
        val hasPhotos = !messagePanel.isVisible && state.gallery != null
        val isPartial = place == Place.PHONE && model.access.value == Access.CHOSEN
        val isOld = place == Place.COMPUTER && hasPhotos && state.problem != null
        val isExpired = state.problem == Problem.EXPIRED
        notice.isVisible = isPartial || isOld
        val text = findViewById<TextView>(R.id.noticeText)
        val button = findViewById<TextView>(R.id.noticeButton)
        button.isVisible = isPartial || isOld
        if (isPartial) {
            text.setText(R.string.chosen_text)
            button.setText(R.string.choose_more)
            button.setOnClickListener { askPermission() }
        } else if (isOld) {
            val reason = if (isExpired) R.string.expired_list else R.string.old_list
            text.text = getString(reason, model.address?.host.orEmpty())
            if (isExpired) {
                button.isVisible = true
                button.setText(R.string.scan_qr)
                button.setOnClickListener { openScanner() }
            } else {
                button.setText(R.string.try_again)
                button.setOnClickListener { model.load(Place.COMPUTER) }
            }
        }
    }

    private fun renderSpinner(isLoading: Boolean) {
        if (!isLoading) {
            spinnerJob?.cancel()
            spinnerJob = null
            spinner.isVisible = false
        } else if (spinnerJob == null) {
            spinnerJob = lifecycleScope.launch {
                delay(SPINNER_WAIT)
                spinner.isVisible = true
            }
        }
    }

    private fun updateBack() {
        val state = model.place.value?.let { model.shelf(it).state.value }
        val isFiltered = state != null && (state.query != Query() || favoritesOnly && state.gallery != null)
        back.isEnabled = viewer?.isOpen == true || grid.selectionCount > 0 || searchBar.isVisible || isFiltered
    }

    private fun renderSelection(count: Int) {
        val active = count > 0
        selectionBar.isVisible = active
        if (active) {
            selectionCount.text = getString(R.string.selected_count, count)
            normalBar.isVisible = false
            searchBar.isVisible = false
        } else {
            val isSearching = searchInput.text.isNotEmpty()
            searchBar.isVisible = isSearching
            normalBar.isVisible = !isSearching
        }
        updateBack()
    }

    private fun shareSelected() {
        val gallery = grid.gallery ?: return
        val photos = grid.photos ?: return
        val indices = grid.selectedSnapshot().filter { it in 0 until photos.size }
        if (indices.isEmpty() || shareJob?.isActive == true) return
        val chosen = indices.map { photos[it] }
        val signal = CancellationSignal()
        shareSignal = signal
        shareJob = lifecycleScope.launch {
            val waiting = showWaiting(this@MainActivity, ::stopSharing)
            val results = try {
                withContext(Dispatchers.IO) {
                    chosen.map {
                        ensureActive()
                        try {
                            Result.success(gallery.share(it, signal, together = chosen))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (problem: Throwable) {
                            Result.failure(problem)
                        }
                    }
                }
            } finally {
                waiting.cancel()
            }
            val problems = results.mapNotNull { it.exceptionOrNull() }
            if (problems.isEmpty()) grid.clearSelection()
            else Toast.makeText(this@MainActivity, shareProblem(problems, chosen.size), Toast.LENGTH_LONG).show()
            val shared = results.mapNotNull { it.getOrNull() }
            if (shared.isEmpty()) return@launch
            val intent = if (shared.size == 1) {
                Intent(Intent.ACTION_SEND)
                    .setType(shared[0].type)
                    .putExtra(Intent.EXTRA_STREAM, shared[0].uri)
            } else {
                val uris = ArrayList<Uri>(shared.map { it.uri })
                Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(Intent.createChooser(intent, getString(R.string.share))) }
        }
    }

    private fun stopSharing() {
        shareJob?.cancel()
        shareSignal.cancel()
    }

    private fun shareProblem(problems: List<Throwable>, count: Int): String {
        val isTooLarge = problems.any { it is TooLarge }
        return when {
            count == 1 -> getString(if (isTooLarge) R.string.too_large else R.string.cannot_copy)
            isTooLarge -> getString(R.string.too_large_together)
            else -> getString(R.string.cannot_copy_some, problems.size, count)
        }
    }

    private fun askPermission() = permissions.launch(photoPermissions)

    private fun openSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun showEverything() {
        val place = model.place.value ?: return
        searchJob?.cancel()
        searchBar.isVisible = false
        if (grid.selectionCount == 0) normalBar.fade(true)
        searchInput.text = null
        searchJob?.cancel()
        favoritesOnly = false
        model.search(place, Query())
        render()
    }

    private fun openSearch() {
        searchInput.setHint(if (model.place.value == Place.PHONE) R.string.search_phone else R.string.search_computer)
        normalBar.isVisible = false
        searchBar.fade(true)
        searchInput.requestFocus()
        WindowCompat.getInsetsController(window, searchInput).show(WindowInsetsCompat.Type.ime())
        updateBack()
    }

    private fun closeSearch() {
        if (!searchBar.isVisible && searchInput.text.isEmpty()) return
        hideKeyboard()
        searchInput.text = null
        searchJob?.cancel()
        searchBar.isVisible = false
        if (grid.selectionCount == 0) normalBar.fade(true)
        val place = model.place.value ?: return
        model.search(place, model.shelf(place).state.value.query.copy(search = ""))
        updateBack()
    }

    private fun hideKeyboard() {
        WindowCompat.getInsetsController(window, searchInput).hide(WindowInsetsCompat.Type.ime())
        searchInput.clearFocus()
    }

    private fun openScanner() {
        hideKeyboard()
        qrScanner.launch(Intent(this, QrScannerActivity::class.java))
    }

    private fun showKinds() {
        val place = model.place.value ?: return
        val query = model.shelf(place).state.value.query
        val menu = PopupMenu(this, filterButton)
        val names = mapOf(Kind.ALL to R.string.all, Kind.PHOTOS to R.string.photos, Kind.VIDEOS to R.string.videos)
        for ((kind, name) in names) {
            menu.menu.add(1, kind.ordinal, kind.ordinal, name).isChecked = kind == query.kind
        }
        menu.menu.setGroupCheckable(1, true, true)
        menu.menu.add(2, FAVORITES_ONLY_ID, names.size, R.string.favorites_only).setCheckable(true).isChecked = favoritesOnly
        menu.setOnMenuItemClickListener {
            if (it.itemId == FAVORITES_ONLY_ID) {
                favoritesOnly = !favoritesOnly
                render()
            } else {
                model.search(place, query.copy(kind = Kind.entries[it.itemId]))
            }
            true
        }
        menu.show()
    }

    private fun showFolders() {
        val place = model.place.value ?: return
        val shelf = model.shelf(place)
        val state = shelf.state.value
        val gallery = state.gallery ?: return
        FolderPanel(
            this,
            lifecycleScope,
            gallery,
            state.query.folder,
            onChosen = { folder ->
                if (place == Place.PHONE) folderName = folder.name
                model.search(place, shelf.state.value.query.copy(folder = folder.path))
            },
            onChange = ::changeComputer,
        ).show()
    }

    private fun connect() {
        val address = parseAddress(addressInput.text.toString())
        if (address == null) {
            addressProblem.isVisible = true
            return
        }
        hideKeyboard()
        addressInput.text = null
        connect(address)
    }

    private fun connect(address: Address) {
        viewer?.finish()
        stopSharing()
        closeSearch()
        keepAnchor()
        model.connect(address)
    }

    private fun changeComputer() {
        val view = layoutInflater.inflate(R.layout.dialog_address, null)
        val input = view.findViewById<EditText>(R.id.newAddress)
        val problem = view.findViewById<View>(R.id.newAddressProblem)
        input.setText(model.address?.toString())
        input.doAfterTextChanged { problem.isVisible = false }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.computer_address)
            .setView(view)
            .setPositiveButton(R.string.connect, null)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.remove) { _, _ ->
                stopSharing()
                closeSearch()
                model.forgetComputer()
            }
            .show()
        view.findViewById<View>(R.id.scanQrButton).setOnClickListener { dialog.dismiss(); openScanner() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = parseAddress(input.text.toString())
            if (address == null) {
                problem.isVisible = true
            } else {
                connect(address)
                dialog.dismiss()
            }
        }
    }

    private fun takeAddress(intent: Intent) {
        val link = intent.data ?: return
        if (link.scheme != "diascope" || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        setIntent(Intent(this, MainActivity::class.java))
        fun value(name: String) = if (link.isHierarchical) link.getQueryParameter(name).orEmpty().trim() else ""
        val known = parseAddress(value("address"))?.withKey(value("token"), value("cert"))
        if (known == null) {
            AlertDialog.Builder(this).setMessage(R.string.bad_link).setPositiveButton(R.string.ok, null).show()
        } else {
            ask(known)
        }
    }

    private fun ask(address: Address) {
        model.askedAddress = address
        question?.dismiss()
        question = AlertDialog.Builder(this)
            .setTitle(getString(R.string.connect_question, address.toString()))
            .setMessage(R.string.connect_question_text)
            .setPositiveButton(R.string.connect) { _, _ ->
                model.askedAddress = null
                connect(address)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> model.askedAddress = null }
            .setOnCancelListener { model.askedAddress = null }
            .show()
    }

    private fun openViewer(index: Int, isAnimated: Boolean, videoPosition: Int = -1) {
        val gallery = grid.gallery ?: return
        val photos = grid.photos ?: return
        hideKeyboard()
        val viewer = viewer ?: Viewer(
            activity = this,
            root = findViewById<ViewStub>(R.id.viewerStub).inflate(),
            behind = main,
            thumbnails = app.thumbnails,
            placeFor = {
                grid.reveal(it)
                placeInWindow(it)
            },
            onTurned = ::loadAround,
            onClosed = {
                render()
                grid.requestFocus()
            },
        ).also { viewer = it }
        viewer.onFavoriteChanged = { grid.starredIds = favorites.all() }
        viewer.applyInsets(insets.left, insets.top, insets.right, insets.bottom)
        viewer.open(gallery, photos, index, if (isAnimated) placeInWindow(index) else null, videoPosition)
        updateBack()
    }

    private fun loadAround(index: Int) {
        val gallery = grid.gallery ?: return
        val timeline = grid.timeline?.takeIf { it.photos === viewer?.photos } ?: return
        app.thumbnails.show(gallery, timeline, maxOf(index - 1, 0), minOf(index + 2, timeline.photos.size))
    }

    private fun placeInWindow(index: Int): RectF? {
        val place = Rect()
        if (!grid.placeOf(index, place)) return null
        val corner = IntArray(2)
        grid.getLocationInWindow(corner)
        place.offset(corner[0], corner[1])
        return RectF(place)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val place = model.place.value ?: return
        val query = model.shelf(place).state.value.query
        outState.putString("place", place.name)
        outState.putString("folder", query.folder)
        outState.putString("folderName", folderName)
        outState.putString("search", query.search)
        outState.putString("kind", query.kind.name)
        outState.putBoolean("favoritesOnly", favoritesOnly)
        keepAnchor()
        model.shelf(place).anchor?.let {
            outState.putLong("anchorId", it.id)
            outState.putLong("anchorTime", it.takenAt)
            outState.putFloat("anchorHidden", it.hidden)
        }
        val open = viewer?.takeIf { it.isOpen } ?: return
        val photo = open.photo ?: return
        outState.putLong("photoId", photo.id)
        outState.putLong("photoTime", photo.takenAt)
        outState.putInt("videoPosition", open.videoPosition)
    }

    private fun restore(saved: Bundle?) {
        if (saved == null) return
        folderName = saved.getString("folderName").orEmpty()
        favoritesOnly = saved.getBoolean("favoritesOnly")
        restored = saved.takeIf { it.containsKey("photoId") }
        val search = saved.getString("search").orEmpty()
        if (search.isNotEmpty()) {
            normalBar.isVisible = false
            searchBar.isVisible = true
            searchInput.setText(search)
        }
        if (model.place.value != null) return
        val place = Place.entries.find { it.name == saved.getString("place") } ?: return
        model.place.value = place
        val shelf = model.shelf(place)
        val kind = Kind.entries.find { it.name == saved.getString("kind") } ?: Kind.ALL
        shelf.state.value = shelf.state.value.copy(query = Query(saved.getString("folder").orEmpty(), search, kind))
        if (saved.containsKey("anchorId")) {
            shelf.anchor = Anchor(saved.getLong("anchorId"), saved.getLong("anchorTime"), saved.getFloat("anchorHidden"))
        }
    }

    private fun photosShown(photos: Photos) {
        viewer?.takeIf { it.isOpen && it.photos !== photos }?.update(photos)
        val saved = restored ?: return
        restored = null
        val index = photos.positionOf(saved.getLong("photoId"), saved.getLong("photoTime"))
        if (index >= 0) openViewer(index, isAnimated = false, saved.getInt("videoPosition"))
    }

    private fun gridScale(name: String?): Float = when (name) {
        GRID_COMPACT -> 0.75f
        GRID_LARGE -> 1.35f
        else -> 1f
    }

    private fun showSettings() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val themeGroup = view.findViewById<RadioGroup>(R.id.themeGroup)
        val gridGroup = view.findViewById<RadioGroup>(R.id.gridGroup)
        val cacheSizeText = view.findViewById<TextView>(R.id.cacheSizeText)
        val clearCacheButton = view.findViewById<View>(R.id.clearCacheButton)
        when (settings.getString(THEME, THEME_SYSTEM)) {
            THEME_DARK -> themeGroup.check(R.id.themeDark)
            THEME_LIGHT -> themeGroup.check(R.id.themeLight)
            else -> themeGroup.check(R.id.themeSystem)
        }
        when (settings.getString(GRID_SIZE, GRID_NORMAL)) {
            GRID_COMPACT -> gridGroup.check(R.id.gridCompact)
            GRID_LARGE -> gridGroup.check(R.id.gridLarge)
            else -> gridGroup.check(R.id.gridNormal)
        }
        question?.dismiss()
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(view)
            .setPositiveButton(R.string.close, null)
            .show()
        question = dialog
        themeGroup.setOnCheckedChangeListener { _, id ->
            val chosen = when (id) {
                R.id.themeDark -> THEME_DARK
                R.id.themeLight -> THEME_LIGHT
                else -> THEME_SYSTEM
            }
            if (chosen == settings.getString(THEME, THEME_SYSTEM)) return@setOnCheckedChangeListener
            settings.edit().putString(THEME, chosen).apply()
            dialog.dismiss()
            recreate()
        }
        gridGroup.setOnCheckedChangeListener { _, id ->
            val chosen = when (id) {
                R.id.gridCompact -> GRID_COMPACT
                R.id.gridLarge -> GRID_LARGE
                else -> GRID_NORMAL
            }
            settings.edit().putString(GRID_SIZE, chosen).apply()
            grid.setScale(gridScale(chosen))
        }
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { dirSize(cacheDir) }
            cacheSizeText.text = getString(R.string.cache_size, sizeLabel(bytes))
        }
        clearCacheButton.setOnClickListener {
            clearCacheButton.isEnabled = false
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { ComputerGallery.clearCache(this@MainActivity) }
                app.thumbnails.trimTo(0)
                reloadBrokenThumbnails()
                cacheSizeText.text = getString(R.string.cache_cleared)
            }
        }
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        val files = dir.listFiles() ?: return 0L
        return files.sumOf { if (it.isFile) it.length() else dirSize(it) }
    }
}
