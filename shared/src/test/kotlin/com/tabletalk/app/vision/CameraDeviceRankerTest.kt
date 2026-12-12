package com.tabletalk.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDeviceRankerTest {

    @Test
    fun rankForMapCam_desktopPrefersRealUsbWebcamOverVirtualAndPrivacyStubs() {
        val raw = listOf(
            CameraDeviceOption(
                id = "AMD Privacy View camera",
                label = "AMD Privacy View camera",
                isBackFacing = false,
                isExternal = false,
                isVirtual = true,
                capabilityCount = 1,
            ),
            CameraDeviceOption(
                id = """\\?\usb#vid_3443&pid_60bb&mi_00#8&10710fd5&0&0000""",
                label = "NexiGo N60 FHD Webcam",
                isBackFacing = false,
                isExternal = true,
                isVirtual = false,
                capabilityCount = 14,
            ),
            CameraDeviceOption(
                id = """\\?\swd#vcamdevapi#31ff4916""",
                label = "Pixel 8a (Windows Virtual Camera)",
                isBackFacing = false,
                isExternal = false,
                isVirtual = true,
                capabilityCount = 1,
            ),
        )

        val ranked = CameraDeviceRanker.rankForMapCam(raw, preferBackFacing = false)
        assertEquals("NexiGo N60 FHD Webcam", ranked[0].label)
        assertTrue(ranked[0].isExternal)
        assertEquals("Pixel 8a (Windows Virtual Camera)", ranked[1].label)
        assertTrue(ranked[1].isVirtual)
        assertEquals("AMD Privacy View camera", ranked[2].label)
        assertTrue(ranked[2].isVirtual)
    }

    @Test
    fun rankForMapCam_mobilePrefersBackCameraThenExternalUsbThenFrontThenVirtual() {
        val raw = listOf(
            CameraDeviceOption(id = "virt0", label = "OBS Virtual Camera", isVirtual = true, capabilityCount = 4),
            CameraDeviceOption(id = "front0", label = "Front Camera (#1)", isBackFacing = false, capabilityCount = 6),
            CameraDeviceOption(id = "usb0", label = "USB / External Camera (#3)", isBackFacing = false, isExternal = true, capabilityCount = 8),
            CameraDeviceOption(id = "back0", label = "Back Camera (#2)", isBackFacing = true, capabilityCount = 10),
        )

        val ranked = CameraDeviceRanker.rankForMapCam(raw, preferBackFacing = true)
        assertEquals(listOf("back0", "usb0", "front0", "virt0"), ranked.map { it.id })
    }

    @Test
    fun pickPreferredCameraId_preservesValidChoiceAndReplacesDefaultOrMissing() {
        val raw = listOf(
            CameraDeviceOption(id = "stub", label = "AMD Privacy View camera", isVirtual = true, capabilityCount = 1),
            CameraDeviceOption(id = "usb-cam", label = "Logitech Brio USB", isExternal = true, capabilityCount = 12),
        )

        assertEquals(
            "usb-cam",
            CameraDeviceRanker.pickPreferredCameraId(raw, currentCameraId = "default", preferBackFacing = false),
        )
        assertEquals(
            "usb-cam",
            CameraDeviceRanker.pickPreferredCameraId(raw, currentCameraId = "unplugged-id", preferBackFacing = false),
        )
        assertEquals(
            "stub",
            CameraDeviceRanker.pickPreferredCameraId(raw, currentCameraId = "stub", preferBackFacing = false),
        )
    }
}
