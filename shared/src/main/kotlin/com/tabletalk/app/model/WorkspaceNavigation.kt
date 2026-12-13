package com.tabletalk.app.model

import com.tabletalk.app.audio.OboeBackendFormatter
import com.tabletalk.app.audio.TableLayoutClass

/**
 * Top-level adaptive workspaces organizing TableTalk across Phone, Alexa Tab 8,
 * Desktop (Windows/Linux/macOS), and iPhone/iPad.
 */
enum class TableWorkspace(
    val label: String,
    val compactLabel: String,
    val subtitle: String,
) {
    AUDIO("Audio", "Audio", "Table Mic · EQ · Noise Control"),
    CALL_AND_MAP("Call & Map", "Call & Map", "Room · Voice Call · Shared Map"),
    SHEET_AND_NOTES("Sheet & Notes", "Sheets", "Character Sheets · Notes"),
    SETUP("Setup", "Setup", "Audio Hardware · Server · Guide"),
    ;

    companion object {
        val DEFAULT_LAUNCH: TableWorkspace = CALL_AND_MAP

        fun fromName(raw: String?): TableWorkspace =
            entries.firstOrNull { it.name == raw } ?: DEFAULT_LAUNCH
    }
}

/**
 * Pure Push-to-Talk mute transition helpers shared across Android, Desktop, and tests.
 */
object PushToTalkEngine {
    fun resolveInitialCallMute(
        joinMutedByDefault: Boolean,
        pushToTalkEnabled: Boolean,
        localRole: PeerRole,
    ): Boolean = localRole == PeerRole.MAP_CAM || joinMutedByDefault || pushToTalkEnabled

    fun resolveMuteForPttToggle(
        enablePtt: Boolean,
        currentlyMuted: Boolean,
        localRole: PeerRole,
    ): Boolean = when {
        localRole == PeerRole.MAP_CAM -> true
        enablePtt -> true
        else -> false
    }

    fun resolveMuteForPttHold(
        pressed: Boolean,
        pushToTalkEnabled: Boolean,
        inVoiceCall: Boolean,
        localRole: PeerRole,
        currentMuted: Boolean,
    ): Boolean = when {
        localRole == PeerRole.MAP_CAM -> true
        !inVoiceCall || !pushToTalkEnabled -> currentMuted
        else -> !pressed
    }
}

enum class AudioSubPane(val label: String) {
    AMPLIFIER("Amplifier & ANC"),
    EQUALIZER("Vocal EQ"),
}

enum class NavigationChromeStyle {
    BOTTOM_BAR,
    LEFT_RAIL,
}

data class WorkspaceSplitSpec(
    val layoutClass: TableLayoutClass,
    val chromeStyle: NavigationChromeStyle,
    val railWidthDp: Float,
    val compactHeaderActions: Boolean,
    val useTwoPaneAudio: Boolean,
    val useTwoPaneCallAndMap: Boolean,
    val callPaneWeight: Float,
    val mapPaneWeight: Float,
    val useTwoPaneSheetNotes: Boolean,
    val useTwoPaneSetup: Boolean,
    val expandedMapCanvas: Boolean,
)

/**
 * Computes responsive navigation chrome and split-pane weights for any window or screen geometry.
 */
object WorkspaceLayoutEngine {
    fun computeSpec(widthDp: Float, heightDp: Float): WorkspaceSplitSpec {
        val layoutClass = OboeBackendFormatter.classifyTabletLayout(widthDp, heightDp)
        val isWideOrMedium = layoutClass != TableLayoutClass.COMPACT
        val chromeStyle = if (isWideOrMedium) {
            NavigationChromeStyle.LEFT_RAIL
        } else {
            NavigationChromeStyle.BOTTOM_BAR
        }
        val railWidthDp = when (layoutClass) {
            TableLayoutClass.COMPACT -> 0f
            TableLayoutClass.MEDIUM_TWO_COL -> 76f
            TableLayoutClass.WIDE_THREE_COL -> 84f
        }
        val callWeight = when (layoutClass) {
            TableLayoutClass.WIDE_THREE_COL -> 0.34f
            TableLayoutClass.MEDIUM_TWO_COL -> 0.38f
            TableLayoutClass.COMPACT -> 1f
        }
        val mapWeight = when (layoutClass) {
            TableLayoutClass.WIDE_THREE_COL -> 0.66f
            TableLayoutClass.MEDIUM_TWO_COL -> 0.62f
            TableLayoutClass.COMPACT -> 1f
        }
        return WorkspaceSplitSpec(
            layoutClass = layoutClass,
            chromeStyle = chromeStyle,
            railWidthDp = railWidthDp,
            compactHeaderActions = widthDp < 520f,
            useTwoPaneAudio = isWideOrMedium,
            useTwoPaneCallAndMap = isWideOrMedium,
            callPaneWeight = callWeight,
            mapPaneWeight = mapWeight,
            useTwoPaneSheetNotes = FloatingMiniSheetEngine.shouldUseSplitView(widthDp, heightDp),
            useTwoPaneSetup = isWideOrMedium,
            expandedMapCanvas = isWideOrMedium,
        )
    }
}

enum class ShortcutMuteAction {
    TOGGLE_VOIP_MIC_MUTE,
    TOGGLE_LISTENER_MUTE,
    TOGGLE_AMPLIFIER_ENGINE,
    NO_OP,
}

data class FloatingSheetToggleResult(
    val nextState: FloatingMiniSheetState,
    val shouldOpenSheetWorkspace: Boolean,
)

/**
 * Pure JVM-testable desktop shortcut behavior (Ctrl/Cmd+Shift+M, Ctrl/Cmd+Shift+F, Space hold-to-point).
 */
object WorkspaceShortcutEngine {

    fun resolveMuteAction(
        inVoiceCall: Boolean,
        localRole: PeerRole,
        isRemoteListener: Boolean,
        isEngineRunning: Boolean,
    ): ShortcutMuteAction = when {
        localRole == PeerRole.MAP_CAM -> ShortcutMuteAction.NO_OP
        inVoiceCall -> ShortcutMuteAction.TOGGLE_VOIP_MIC_MUTE
        isRemoteListener && isEngineRunning -> ShortcutMuteAction.TOGGLE_LISTENER_MUTE
        else -> ShortcutMuteAction.TOGGLE_AMPLIFIER_ENGINE
    }

    fun toggleFloatingSheetShortcut(
        current: FloatingMiniSheetState,
        activeCharacterId: String?,
        activePageId: String?,
        activePageTitle: String?,
    ): FloatingSheetToggleResult {
        if (current.isPinned) {
            return FloatingSheetToggleResult(
                nextState = FloatingMiniSheetEngine.setCollapsed(current, !current.isCollapsed),
                shouldOpenSheetWorkspace = false,
            )
        }
        if (!activeCharacterId.isNullOrBlank() && !activePageId.isNullOrBlank()) {
            return FloatingSheetToggleResult(
                nextState = FloatingMiniSheetEngine.pinPage(
                    existing = current,
                    characterId = activeCharacterId,
                    pageId = activePageId,
                    pageTitle = activePageTitle.orEmpty(),
                    crop = current.savedCrop,
                ),
                shouldOpenSheetWorkspace = false,
            )
        }
        return FloatingSheetToggleResult(
            nextState = current,
            shouldOpenSheetWorkspace = true,
        )
    }

    fun shouldActivateSpaceHoldToPoint(
        activeWorkspace: TableWorkspace,
        quickMapSetupOpen: Boolean,
        calibratingMapCam: Boolean,
        textInputFocused: Boolean,
        miniSheetQuickEdit: Boolean,
    ): Boolean = activeWorkspace == TableWorkspace.CALL_AND_MAP &&
        !quickMapSetupOpen &&
        !calibratingMapCam &&
        !textInputFocused &&
        !miniSheetQuickEdit
}
