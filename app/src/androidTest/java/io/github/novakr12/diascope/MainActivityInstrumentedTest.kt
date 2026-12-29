package io.github.novakr12.diascope

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityInstrumentedTest {
    private companion object {
        const val SAMPLE_ID = "androidTest-smoke-favorite"
    }

    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var context: Context

    @Before
    fun launchMainActivity() {
        context = ApplicationProvider.getApplicationContext()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun cleanUp() {
        scenario.close()
        FavoritesStore(context).cleanUp(SAMPLE_ID)
    }

    @Test
    fun contextUsesAppPackageName() {
        assertEquals("io.github.novakr12.diascope", context.packageName)
    }

    @Test
    fun topBarAndPlacesAreDisplayed() {
        onView(withId(R.id.topBar)).check(matches(isDisplayed()))
        onView(withId(R.id.places)).check(matches(isDisplayed()))
    }

    @Test
    fun favoritesToggleAndPersistOnDevice() {
        val store = FavoritesStore(context)
        store.cleanUp(SAMPLE_ID)
        assertFalse(store.isStarred(SAMPLE_ID))

        assertTrue(store.toggle(SAMPLE_ID))
        assertTrue(FavoritesStore(context).isStarred(SAMPLE_ID))
        assertTrue(SAMPLE_ID in FavoritesStore(context).all())

        assertFalse(store.toggle(SAMPLE_ID))
        assertFalse(FavoritesStore(context).isStarred(SAMPLE_ID))
    }

    private fun FavoritesStore.cleanUp(id: String) {
        if (isStarred(id)) toggle(id)
    }
}
