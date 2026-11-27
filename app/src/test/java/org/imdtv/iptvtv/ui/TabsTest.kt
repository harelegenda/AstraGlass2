package org.imdtv.iptvtv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TabsTest {
    @Test fun sportsFollowsLiveWithBothOptionalTabsEnabled() =
        assertEquals(listOf(Tab.SEARCH, Tab.LIVE, Tab.SPORTS, Tab.MOVIES, Tab.SERIES, Tab.RECORDINGS, Tab.SETTINGS), visibleTabs(true, true))
    @Test fun sportsFollowsLiveWithoutRecordings() =
        assertEquals(listOf(Tab.SEARCH, Tab.LIVE, Tab.SPORTS, Tab.MOVIES, Tab.SERIES, Tab.SETTINGS), visibleTabs(false, true))
    @Test fun optionalTabsCanBothBeHidden() =
        assertEquals(listOf(Tab.SEARCH, Tab.LIVE, Tab.MOVIES, Tab.SERIES, Tab.SETTINGS), visibleTabs(false, false))

    @Test fun recordingsHiddenWhenOff() = assertFalse(Tab.RECORDINGS in visibleTabs(false))
    @Test fun recordingsBeforeSettingsWhenOn() =
        assertEquals(listOf(Tab.SEARCH, Tab.LIVE, Tab.MOVIES, Tab.SERIES, Tab.RECORDINGS, Tab.SETTINGS), visibleTabs(true))
}
