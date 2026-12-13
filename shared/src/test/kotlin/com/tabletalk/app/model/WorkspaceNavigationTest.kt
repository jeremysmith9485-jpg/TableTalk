package com.tabletalk.app.model

import com.tabletalk.app.audio.TableLayoutClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceNavigationTest {

    @Test
    fun tableWorkspace_defaultLaunchIsCallAndMapAndFromNameRoundTrips() {
        assertEquals(TableWorkspace.CALL_AND_MAP, TableWorkspace.DEFAULT_LAUNCH)
        assertEquals(TableWorkspace.DEFAULT_LAUNCH, TableWorkspace.fromName(null))
        assertEquals(TableWorkspace.DEFAULT_LAUNCH, TableWorkspace.fromName("UNKNOWN"))
        for (ws in TableWorkspace.entries) {
            assertEquals(ws, TableWorkspace.fromName(ws.name))
        }
    }

    @Test
    fun workspaceLayoutEngine_mapsPhoneAlexaTab8AndDesktopCorrectly() {
        // Phone 390x844 -> bottom bar + single-pane + switcher
        val phone = WorkspaceLayoutEngine.computeSpec(widthDp = 390f, heightDp = 844f)
        assertEquals(TableLayoutClass.COMPACT, phone.layoutClass)
        assertEquals(NavigationChromeStyle.BOTTOM_BAR, phone.chromeStyle)
        assertTrue(phone.compactHeaderActions)
        assertFalse(phone.useTwoPaneAudio)
        assertFalse(phone.useTwoPaneCallAndMap)
        assertFalse(phone.useTwoPaneSheetNotes)
        assertFalse(phone.useTwoPaneSetup)
        assertFalse(phone.expandedMapCanvas)

        // Alexa Tablet 8 portrait -> bottom bar + single-pane
        val alexaPortrait = WorkspaceLayoutEngine.computeSpec(widthDp = 600f, heightDp = 1005f)
        assertEquals(TableLayoutClass.COMPACT, alexaPortrait.layoutClass)
        assertEquals(NavigationChromeStyle.BOTTOM_BAR, alexaPortrait.chromeStyle)

        // Alexa Tablet 8 landscape (across hdpi / tvdpi / 180dpi / mdpi) -> left rail + 2-pane split
        for ((w, h) in listOf(893f to 533f, 1005f to 600f, 1191f to 711f)) {
            val tabLand = WorkspaceLayoutEngine.computeSpec(widthDp = w, heightDp = h)
            assertEquals(TableLayoutClass.MEDIUM_TWO_COL, tabLand.layoutClass)
            assertEquals(NavigationChromeStyle.LEFT_RAIL, tabLand.chromeStyle)
            assertEquals(76f, tabLand.railWidthDp, 0.01f)
            assertTrue(tabLand.useTwoPaneAudio)
            assertTrue(tabLand.useTwoPaneCallAndMap)
            assertTrue(tabLand.useTwoPaneSheetNotes)
            assertTrue(tabLand.useTwoPaneSetup)
            assertTrue(tabLand.expandedMapCanvas)
            assertEquals(1f, tabLand.callPaneWeight + tabLand.mapPaneWeight, 0.001f)
        }

        // Desktop default 1180x760 & Wide 1440x900 -> left rail + split panes
        val desktop = WorkspaceLayoutEngine.computeSpec(widthDp = 1180f, heightDp = 760f)
        assertEquals(NavigationChromeStyle.LEFT_RAIL, desktop.chromeStyle)
        assertTrue(desktop.useTwoPaneCallAndMap)
        assertTrue(desktop.useTwoPaneSheetNotes)

        val wideDesktop = WorkspaceLayoutEngine.computeSpec(widthDp = 1440f, heightDp = 900f)
        assertEquals(TableLayoutClass.WIDE_THREE_COL, wideDesktop.layoutClass)
        assertEquals(NavigationChromeStyle.LEFT_RAIL, wideDesktop.chromeStyle)
        assertEquals(84f, wideDesktop.railWidthDp, 0.01f)
        assertEquals(0.34f, wideDesktop.callPaneWeight, 0.001f)
        assertEquals(0.66f, wideDesktop.mapPaneWeight, 0.001f)
    }

    @Test
    fun workspaceShortcutEngine_resolvesMuteFloatingSheetAndSpaceHoldToPoint() {
        // Ctrl/Cmd+Shift+M priority: MapCam no-op > In-call mic mute > Remote listener mute > Amplifier engine
        assertEquals(
            ShortcutMuteAction.NO_OP,
            WorkspaceShortcutEngine.resolveMuteAction(
                inVoiceCall = true,
                localRole = PeerRole.MAP_CAM,
                isRemoteListener = true,
                isEngineRunning = true,
            ),
        )
        assertEquals(
            ShortcutMuteAction.TOGGLE_VOIP_MIC_MUTE,
            WorkspaceShortcutEngine.resolveMuteAction(
                inVoiceCall = true,
                localRole = PeerRole.PLAYER,
                isRemoteListener = true,
                isEngineRunning = true,
            ),
        )
        assertEquals(
            ShortcutMuteAction.TOGGLE_LISTENER_MUTE,
            WorkspaceShortcutEngine.resolveMuteAction(
                inVoiceCall = false,
                localRole = PeerRole.PLAYER,
                isRemoteListener = true,
                isEngineRunning = true,
            ),
        )
        assertEquals(
            ShortcutMuteAction.TOGGLE_AMPLIFIER_ENGINE,
            WorkspaceShortcutEngine.resolveMuteAction(
                inVoiceCall = false,
                localRole = PeerRole.GM,
                isRemoteListener = false,
                isEngineRunning = false,
            ),
        )

        // Ctrl/Cmd+Shift+F with no pinned sheet & no imported pages opens Sheet & Notes workspace
        val emptyRes = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(
            current = FloatingMiniSheetState(),
            activeCharacterId = null,
            activePageId = null,
            activePageTitle = null,
        )
        assertTrue(emptyRes.shouldOpenSheetWorkspace)
        assertFalse(emptyRes.nextState.isPinned)

        // Ctrl/Cmd+Shift+F with active sheet page pins & opens it
        val pinRes = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(
            current = FloatingMiniSheetState(
                savedCrop = SavedZoomCrop(scale = 2.6f, focusNormX = 0.72f, focusNormY = 0.25f),
            ),
            activeCharacterId = "char_1",
            activePageId = "page_1",
            activePageTitle = "Lyra · Page 1",
        )
        assertFalse(pinRes.shouldOpenSheetWorkspace)
        assertTrue(pinRes.nextState.isPinned)
        assertFalse(pinRes.nextState.isCollapsed)
        assertEquals("page_1", pinRes.nextState.pageId)
        assertEquals(2.6f, pinRes.nextState.savedCrop.scale, 0.001f)

        // Subsequent toggle collapses & expands preserving crop
        val collapsedRes = WorkspaceShortcutEngine.toggleFloatingSheetShortcut(
            current = pinRes.nextState,
            activeCharacterId = "char_1",
            activePageId = "page_1",
            activePageTitle = "Lyra · Page 1",
        )
        assertTrue(collapsedRes.nextState.isPinned)
        assertTrue(collapsedRes.nextState.isCollapsed)
        assertEquals(2.6f, collapsedRes.nextState.savedCrop.scale, 0.001f)

        // Space hold-to-point activates ONLY on Call & Map without modal overlays or quick-edit
        assertTrue(
            WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                activeWorkspace = TableWorkspace.CALL_AND_MAP,
                quickMapSetupOpen = false,
                calibratingMapCam = false,
                textInputFocused = false,
                miniSheetQuickEdit = false,
            ),
        )
        assertFalse(
            WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                activeWorkspace = TableWorkspace.SHEET_AND_NOTES,
                quickMapSetupOpen = false,
                calibratingMapCam = false,
                textInputFocused = false,
                miniSheetQuickEdit = false,
            ),
        )
        assertFalse(
            WorkspaceShortcutEngine.shouldActivateSpaceHoldToPoint(
                activeWorkspace = TableWorkspace.CALL_AND_MAP,
                quickMapSetupOpen = true,
                calibratingMapCam = false,
                textInputFocused = false,
                miniSheetQuickEdit = false,
            ),
        )
    }
}
