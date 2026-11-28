package org.imdtv.iptvtv.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.close
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.*
import org.imdtv.iptvtv.data.model.Kind
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.RealObject
import org.robolectric.util.ReflectionHelpers

/** Real settings screens and Room flows: display snapshots must never become stored order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi", shadows = [VisibilityTestApplication::class])
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.test.ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VisibilityScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<IptvApp>()
    private val db get() = app.container.db
    private lateinit var vm: SettingsViewModel
    private val store = ViewModelStore()
    private var provider = 0L
    private val workExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var workManager: androidx.work.impl.WorkManagerImpl
    private var cats = emptyList<CategoryEntity>()
    private var kind by mutableStateOf(Kind.LIVE)
    private var screen by mutableStateOf(0) // 0 categories, 1 channels, 2 closed

    @Before fun seed() = runBlocking {
        Dispatchers.setMain(mainDispatcher)
        // WorkManager's singleton otherwise retains the previous Robolectric app's SQLite connection.
        val workConfig = androidx.work.Configuration.Builder()
            .setExecutor(workExecutor).setTaskExecutor(workExecutor).build()
        workManager = TestWorkManagerImpl(app, workConfig, androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor(workExecutor))
        androidx.work.impl.WorkManagerImpl.setDelegate(workManager)
        provider = db.insertTestProvider("Visibility fixture")
        for (k in Kind.entries) {
            db.categoryDao().upsert(listOf("A", "B", "C").mapIndexed { i, name ->
                CategoryEntity(providerId = provider, kind = k, remoteId = "$k$name", name = "$k $name",
                    sortOrder = i, hidden = i == 0, sortBy = SortBy.MANUAL)
            })
        }
        cats = db.categoryDao().all(provider, Kind.LIVE)
        cats.forEach { cat ->
            db.channelDao().upsert(listOf("X", "Y", "Z").mapIndexed { i, name ->
                ChannelEntity(providerId = provider, categoryId = cat.id, remoteId = "${cat.id}$name", name = "${cat.name} $name",
                    logo = null, number = i + 1, tvgId = null, streamUrl = "http://fixture/$i", hidden = i == 0, sortOrder = i)
            })
        }
        app.container.providerRepository.setActive(provider)
        vm = SettingsViewModel(app)
        store.put("settings", vm)
    }

    @After fun clear() {
        if (::vm.isInitialized) {
            val job = vm.viewModelScope.coroutineContext[kotlinx.coroutines.Job]!!
            rule.runOnIdle { screen = 2; store.clear(); job.cancel() }
            rule.waitUntil(10_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                mainDispatcher.scheduler.runCurrent()
                rule.waitForIdle()
                job.isCompleted
            }
        }
        workManager.close()
        workExecutor.shutdown()
        assertTrue(workExecutor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
        androidx.work.impl.WorkManagerImpl.setDelegate(null)
        Dispatchers.resetMain()
    }

    private fun show(manage: Boolean = false) {
        screen = if (manage) 1 else 0
        rule.setContent {
            val first = remember { FocusRequester() }
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            Column(Modifier.fillMaxSize()) {
                when (screen) {
                    0 -> CategoryListPage(vm, kind, first) { screen = 2 }
                    1 -> ManageChannelsPage(vm, first) { screen = 2 }
                }
            }
        }
    }

    private fun node(text: String) = rule.onNodeWithText(text, substring = true)
    private fun await(text: String) = rule.waitUntil(10_000) {
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    private fun order(vararg names: String) {
        val tops = names.map { node(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("Expected order ${names.toList()}", tops.sorted(), tops)
    }
    private fun focus(text: String) { node(text).performSemanticsAction(SemanticsActions.RequestFocus) { it() }; node(text).assertIsFocused() }
    private fun press(text: String, key: Key) { node(text).performKeyInput { pressKey(key) }; rule.waitForIdle() }
    private fun longOk(text: String) { focus(text); node(text).performTouchInput { longClick() }; rule.waitForIdle() }

    private fun remote(action: Int, code: Int, repeat: Int = 0) {
        rule.runOnIdle {
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(0L, android.os.SystemClock.uptimeMillis(), action, code, repeat))
        }
    }

    private fun heldOkAcrossJump(label: String) {
        focus(label)
        remote(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        rule.runOnIdle {
            // Both events in one UI turn: repeat 2 reaches the parked focus before recomposition.
            for (repeat in 1..2) {
                assertTrue(rule.activity.dispatchKeyEvent(android.view.KeyEvent(0L, android.os.SystemClock.uptimeMillis(),
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER, repeat)))
            }
        }
        await("↕ $label")
        node(label).assertIsFocused().assertIsDisplayed()
        remote(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 3)
        remote(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitForIdle()
        node("↕ $label").assertIsFocused()
    }

    private fun categoryRemoteRegression(k: Kind) {
        kind = k
        runBlocking { db.categoryDao().upsert((1..35).map {
            CategoryEntity(providerId = provider, kind = k, remoteId = "jump$it", name = "Jump $it", sortOrder = it + 3)
        }) }
        show()
        await("$k B")
        val label = "$k A"
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        heldOkAcrossJump(label)
        press(label, Key.DirectionDown)
        rule.waitUntil(10_000) { runBlocking { db.categoryDao().all(provider, k)[1].name == label } }
        node("↕ $label").assertIsFocused()
        // Only a new complete short OK may drop it.
        press(label, Key.DirectionCenter)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ $label").fetchSemanticsNodes().isEmpty() }
        node(label).assertIsFocused()
        assertTrue(runBlocking { db.categoryDao().all(provider, k).single { it.name == label }.hidden })
    }

    @Test fun seriesRemoteHoldSurvivesLazyDisposalAndOriginalKeyUp() = categoryRemoteRegression(Kind.SERIES)
    @Test fun liveRemoteHoldSurvivesLazyDisposalAndOriginalKeyUp() = categoryRemoteRegression(Kind.LIVE)
    @Test fun movieRemoteHoldSurvivesLazyDisposalAndOriginalKeyUp() = categoryRemoteRegression(Kind.MOVIE)

    @Test fun channelRemoteHoldSurvivesLazyDisposalAndOriginalKeyUp() {
        val cat = cats[1]
        runBlocking { db.channelDao().upsert((1..35).map {
            ChannelEntity(providerId = provider, categoryId = cat.id, remoteId = "jump$it", name = "Jump $it",
                logo = null, number = it + 3, tvgId = null, streamUrl = "http://fixture/$it", sortOrder = it + 3)
        }) }
        show(manage = true)
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B Y")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("LIVE B X"))
        heldOkAcrossJump("LIVE B X")
        press("LIVE B X", Key.DirectionDown)
        rule.waitUntil(10_000) { runBlocking { db.channelDao().allByCategory(cat.id)[1].name == "LIVE B X" } }
        node("↕ LIVE B X").assertIsFocused()
        press("LIVE B X", Key.Back)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE B X").fetchSemanticsNodes().isEmpty() }
        node("LIVE B X").assertIsFocused()
        assertEquals("LIVE B X", runBlocking { db.channelDao().allByCategory(cat.id).first().name })
    }

    @Test fun categoryToggleKeepsFocusAndPositionAndReopeningRegroupsWithoutWritingOrder() {
        val before = runBlocking { db.categoryDao().all(provider, Kind.LIVE) }
        show()
        await("LIVE B")
        order("LIVE B", "LIVE C", "LIVE A")
        focus("LIVE B")
        press("LIVE B", Key.DirectionCenter)
        node("LIVE B").assertIsFocused()
        order("LIVE B", "LIVE C", "LIVE A")
        rule.waitUntil(10_000) { runBlocking { db.categoryDao().all(provider, Kind.LIVE).single { it.name == "LIVE B" }.hidden } }
        assertEquals(before.map { it.id to it.sortOrder }, runBlocking { db.categoryDao().all(provider, Kind.LIVE) }.map { it.id to it.sortOrder })
        rule.runOnIdle { screen = 2 }
        rule.runOnIdle { screen = 0 }
        await("LIVE C")
        order("LIVE C", "LIVE A", "LIVE B")
    }

    @Test fun kindAndProviderSwitchCreateFreshSnapshotsIncludingPreviouslyEmptyCatalogue() {
        show()
        await("LIVE B")
        rule.runOnIdle { kind = Kind.MOVIE }
        await("MOVIE B")
        order("MOVIE B", "MOVIE C", "MOVIE A")
        val next = runBlocking { db.insertTestProvider("Empty provider").also { app.container.providerRepository.setActive(it) } }
        rule.waitUntil(10_000) { rule.onAllNodesWithText("MOVIE B").fetchSemanticsNodes().isEmpty() }
        runBlocking {
            db.categoryDao().upsert(listOf(
                CategoryEntity(providerId = next, kind = Kind.MOVIE, remoteId = "h", name = "New hidden", hidden = true),
                CategoryEntity(providerId = next, kind = Kind.MOVIE, remoteId = "s", name = "New shown", sortOrder = 1)))
        }
        await("New shown")
        order("New shown", "New hidden")
        runBlocking { app.container.providerRepository.setActive(provider) }
        await("MOVIE B")
        order("MOVIE B", "MOVIE C", "MOVIE A")
        rule.runOnIdle { kind = Kind.SERIES }
        await("SERIES B")
        order("SERIES B", "SERIES C", "SERIES A")
    }

    @Test fun openingGroupedScreensDoesNotWriteCatalogueOrFavouriteOrderOrChangeLiveLists() {
        val ch = runBlocking { db.channelDao().allByCategory(cats[1].id)[1] }
        runBlocking { db.favouriteDao().add(FavouriteEntity(provider, Kind.LIVE, ch.id, 1L, sortOrder = 7)) }
        val beforeCats = runBlocking { db.categoryDao().all(provider, Kind.LIVE) }
        val beforeChannels = runBlocking { db.channelDao().byProvider(provider) }
        val beforeFavs = runBlocking { db.favouriteDao().observe(provider, Kind.LIVE).first() }
        val rail = org.imdtv.iptvtv.data.repo.RailRepository(db)
        val beforeRail = runBlocking { rail.rail(provider).first() }
        val beforeLive = runBlocking { db.channelDao().observeByCategory(cats[1].id).first() }
        show()
        await("LIVE B")
        order("LIVE B", "LIVE C", "LIVE A")
        rule.runOnIdle { screen = 1 }
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B Y")
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        assertEquals(beforeCats, runBlocking { db.categoryDao().all(provider, Kind.LIVE) })
        assertEquals(beforeChannels, runBlocking { db.channelDao().byProvider(provider) })
        assertEquals(beforeFavs, runBlocking { db.favouriteDao().observe(provider, Kind.LIVE).first() })
        assertEquals(beforeRail, runBlocking { rail.rail(provider).first() })
        assertEquals(beforeLive, runBlocking { db.channelDao().observeByCategory(cats[1].id).first() })
    }

    @Test fun movingAnOffscreenHiddenCategoryRestoresFocusAcrossBothLongJumps() {
        runBlocking { db.categoryDao().upsert((1..35).map {
            CategoryEntity(providerId = provider, kind = Kind.LIVE, remoteId = "extra$it", name = "Extra $it", sortOrder = it + 3)
        }) }
        show()
        await("LIVE B")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("LIVE A"))
        longOk("LIVE A")
        node("LIVE A").assertIsFocused().assertIsDisplayed()
        press("LIVE A", Key.DirectionCenter)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE A").fetchSemanticsNodes().isEmpty() }
        node("LIVE A").assertIsFocused().assertIsDisplayed()
        assertEquals("LIVE A", runBlocking { db.categoryDao().all(provider, Kind.LIVE).first().name })
    }

    @Test fun categoryMoveUsesRealOrderAndBackRestoresItBeforeRegrouping() {
        show()
        await("LIVE B")
        longOk("LIVE C")
        order("LIVE A", "LIVE B", "LIVE C")
        node("LIVE C").assertIsFocused()
        press("LIVE C", Key.DirectionUp)
        rule.waitUntil(10_000) { runBlocking { db.categoryDao().all(provider, Kind.LIVE).map { it.name } == listOf("LIVE A", "LIVE C", "LIVE B") } }
        press("LIVE C", Key.Back)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE C").fetchSemanticsNodes().isEmpty() }
        order("LIVE B", "LIVE C", "LIVE A")
        node("LIVE C").assertIsFocused()
        assertEquals(listOf("LIVE A", "LIVE B", "LIVE C"), runBlocking { db.categoryDao().all(provider, Kind.LIVE).map { it.name } })
    }

    @Test fun channelsKeepFocusThroughSingleAndBatchToggleAndCategoryVisitsResetOrder() {
        show(manage = true)
        await("LIVE B")
        order("LIVE B", "LIVE C", "LIVE A")
        node("LIVE B").performClick()
        await("LIVE B Y")
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        focus("LIVE B Y")
        press("LIVE B Y", Key.DirectionCenter)
        node("LIVE B Y").assertIsFocused()
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        node("Select channels").performClick()
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("LIVE B Z"))
        node("LIVE B Z").performClick()
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Hide or show channels"))
        node("Hide or show channels").performClick()
        node("Hide Channels").performClick()
        await("Select channels")
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        rule.waitUntil(10_000) { runBlocking { db.channelDao().allByCategory(cats[1].id).all { it.hidden } } }
        assertEquals(listOf(0, 1, 2), runBlocking { db.channelDao().allByCategory(cats[1].id).map { it.sortOrder } })
        // Back through the real BackHandler, then reopen another category and return.
        back()
        await("LIVE C")
        node("LIVE C").performClick()
        await("LIVE C Y")
        order("LIVE C Y", "LIVE C Z", "LIVE C X")
        back()
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B X")
        order("LIVE B X", "LIVE B Y", "LIVE B Z")
    }

    @Test fun channelMoveBackAndDropPreserveFocusAndOnlyExplicitMoveChangesStoredOrder() {
        show(manage = true)
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B Z")
        longOk("LIVE B Z")
        order("LIVE B X", "LIVE B Y", "LIVE B Z")
        node("LIVE B Z").assertIsFocused()
        press("LIVE B Z", Key.DirectionUp)
        rule.waitUntil(10_000) { runBlocking { db.channelDao().allByCategory(cats[1].id)[1].name == "LIVE B Z" } }
        press("LIVE B Z", Key.Back)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE B Z").fetchSemanticsNodes().isEmpty() }
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        node("LIVE B Z").assertIsFocused()
        longOk("LIVE B Z")
        press("LIVE B Z", Key.DirectionUp)
        rule.waitUntil(10_000) { runBlocking { db.channelDao().allByCategory(cats[1].id)[1].name == "LIVE B Z" } }
        press("LIVE B Z", Key.DirectionCenter)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE B Z").fetchSemanticsNodes().isEmpty() }
        order("LIVE B Z", "LIVE B Y", "LIVE B X")
        node("LIVE B Z").assertIsFocused()
    }

    @Test fun firstMoveFromPlaylistSortMaterialisesTheUngroupedOrderBeforePickingUp() {
        runBlocking { db.categoryDao().setSortBy(cats[1].id, SortBy.PLAYLIST) }
        show(manage = true)
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B Y")
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        longOk("LIVE B Y")
        await("Confirm")
        node("Confirm").performClick()
        await("↕ LIVE B Y")
        order("LIVE B X", "LIVE B Y", "LIVE B Z")
        node("LIVE B Y").assertIsFocused()
        assertEquals(listOf("LIVE B X", "LIVE B Y", "LIVE B Z"), runBlocking { db.channelDao().allByCategory(cats[1].id).map { it.name } })
        back()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("↕ LIVE B Y").fetchSemanticsNodes().isEmpty() }
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        node("LIVE B Y").assertIsFocused()
    }

    @Test fun explicitSortOnceRefreshesAnAlreadyManualVisit() {
        runBlocking {
            val original = db.channelDao().allByCategory(cats[1].id)
            original.forEachIndexed { index, ch -> db.channelDao().setSortOrder(ch.id, 2 - index) }
        }
        show(manage = true)
        await("LIVE B")
        node("LIVE B").performClick()
        await("LIVE B Y")
        order("LIVE B Z", "LIVE B Y", "LIVE B X")
        node("Sort by…").performClick()
        node("Sort A–Z once").performClick()
        await("Confirm")
        node("Confirm").performClick()
        rule.waitUntil(10_000) {
            val y = node("LIVE B Y").fetchSemanticsNode().boundsInRoot.top
            val z = node("LIVE B Z").fetchSemanticsNode().boundsInRoot.top
            y < z
        }
        order("LIVE B Y", "LIVE B Z", "LIVE B X")
        assertEquals(listOf("LIVE B X", "LIVE B Y", "LIVE B Z"), runBlocking { db.channelDao().allByCategory(cats[1].id).map { it.name } })
    }

    private fun back() { rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
}

/** Settings need real repositories, but no startup workers, player, or unrelated background sync. */
@Implements(IptvApp::class)
class VisibilityTestApplication : org.robolectric.shadows.ShadowApplication() {
    @RealObject private lateinit var app: IptvApp
    @Implementation fun onCreate() {
        ReflectionHelpers.setField(app, "container", org.imdtv.iptvtv.AppContainer(app))
    }
}
