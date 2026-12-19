package org.imdtv.iptvtv.ui.home

import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.*
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.settings.HomeContentType
import org.imdtv.iptvtv.ui.settings.VisibilityTestApplication
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [VisibilityTestApplication::class])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomeResumeTest {
    private val app get() = ApplicationProvider.getApplicationContext<IptvApp>()
    private val store = ViewModelStore()

    @Before fun setup() { Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun clear() { store.clear(); Dispatchers.resetMain() }

    @Test fun heroFiltersNeverHideResumeButHiddenAndLockedCategoriesStillDo() = runBlocking {
        val db = app.container.db
        val provider = db.insertTestProvider()
        app.container.providerRepository.setActive(provider)
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) {
            db.categoryDao().upsert(listOf(
                CategoryEntity(providerId = provider, kind = kind, remoteId = "visible", name = "Drama"),
                CategoryEntity(providerId = provider, kind = kind, remoteId = "hidden", name = "Hidden", hidden = true),
                CategoryEntity(providerId = provider, kind = kind, remoteId = "locked", name = "Locked", parentalLock = true),
            ))
            for (cat in db.categoryDao().all(provider, kind)) {
                if (kind == Kind.MOVIE) db.movieDao().upsert(listOf(MovieEntity(providerId = provider,
                    categoryId = cat.id, remoteId = cat.remoteId, name = cat.remoteId, poster = null,
                    year = null, rating = null, streamUrl = null)))
                else db.seriesDao().upsert(listOf(SeriesEntity(providerId = provider, categoryId = cat.id,
                    remoteId = cat.remoteId, name = cat.remoteId, poster = null, year = null, rating = null)))
            }
            val items = if (kind == Kind.MOVIE) db.movieDao().byProvider(provider).map { it.id }
                else db.seriesDao().byProvider(provider).map { it.id }
            items.forEach { db.progressDao().upsert(ProgressEntity(provider, kind, it, 90_000, 3_600_000,
                System.currentTimeMillis(), false)) }
        }
        for (type in HomeContentType.entries) {
            app.container.settings.update { it.copy(homeContentType = type, homeGenres = setOf("HORROR"), parentalOn = true) }
            val vm = HomeViewModel(app)
            store.put("home", vm)
            withTimeout(10_000) {
                assertEquals(listOf("visible"), vm.continueMovies.first { it.isNotEmpty() }.map { it.item.name })
                assertEquals(listOf("visible"), vm.continueSeries.first { it.isNotEmpty() }.map { it.item.name })
            }
        }
    }
}
