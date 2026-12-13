import AVFoundation
import CoreGraphics
import CoreImage
import CoreMedia
import CoreVideo
import Foundation
import WebRTC

/// Full-duplex Apple (iOS & macOS) WebRTC Opus + adaptive `AVCaptureSession` face-cam engine.
///
/// - On iOS (`#if os(iOS)`), custom `TableTalkRtcAudioDevice` keeps `CoreAudioEngine` in full charge
///   of hardware audio, route-aware `TableTalkAec`, and Headphone ANC.
/// - On macOS (`#if os(macOS)`), WebRTC shares the CoreAudio HAL alongside `MacCoreAudioEngine`.
/// - Opus audio senders keep `.high` network priority + `4.0x` bitrate weight while face-cam video
///   scales `720p -> 360p -> 180p -> PAUSED` when bandwidth tightens.
final class AppleWebRtcEngine: NSObject, RtcPeerEngineFactory, AVCaptureVideoDataOutputSampleBufferDelegate {
    private static var sslInitialized = false
    private static let sslLock = NSLock()
    private static let previewIntervalSec: CFTimeInterval = 0.066

    var onPeerAudioLevel: ((String, Float) -> Void)?
    var onVideoFrame: ((String, CGImage?) -> Void)?
    var onNetworkQualitySample: ((NetworkQualitySample) -> Void)?
    var onMapCameraStateChanged: ((Bool, String?) -> Void)?

    #if os(iOS)
    private let audioDevice: TableTalkRtcAudioDevice
    #endif
    private let factory: RTCPeerConnectionFactory
    private let sharedAudioSource: RTCAudioSource
    private let sharedVideoSource: RTCVideoSource
    private let dummyCapturer: RTCVideoCapturer
    private let sharedMapVideoSource: RTCVideoSource
    private let mapDummyCapturer: RTCVideoCapturer
    private let signalQueue = DispatchQueue(label: "com.tabletalk.voip.signal")
    private let cameraQueue = DispatchQueue(label: "com.tabletalk.voip.camera")
    private let mapCameraQueue = DispatchQueue(label: "com.tabletalk.voip.mapcamera")
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let mapWarper = ApplePerspectiveWarper(useSoftwareRenderer: false)

    private let cameraLock = NSLock()
    private var captureSession: AVCaptureSession?
    private var cameraRunning = false
    private var lastLocalPreviewTime: CFTimeInterval = 0

    private var mapCaptureSession: AVCaptureSession?
    private var mapCaptureDevice: AVCaptureDevice?
    private var mapVideoDataOutput: AVCaptureVideoDataOutput?
    private var mapCameraRunning = false
    private var mapConfig = MapCamCalibrationConfig()
    private var mapPool: CVPixelBufferPool?
    private var mapPoolWidth = 0
    private var mapPoolHeight = 0
    private var lastMapRawPreviewTime: CFTimeInterval = 0
    private var lastMapLocalPreviewTime: CFTimeInterval = 0

    init(
        popNearEndTx: @escaping (UnsafeMutablePointer<Float>, UInt32) -> UInt32,
        pushFarEndRx: @escaping (UnsafePointer<Float>, UInt32) -> UInt32
    ) {
        Self.sslLock.lock()
        if !Self.sslInitialized {
            RTCInitializeSSL()
            Self.sslInitialized = true
        }
        Self.sslLock.unlock()

        let encoderFactory = RTCDefaultVideoEncoderFactory()
        let decoderFactory = RTCDefaultVideoDecoderFactory()
        #if os(iOS)
        let device = TableTalkRtcAudioDevice(popNearEndTx: popNearEndTx, pushFarEndRx: pushFarEndRx)
        self.audioDevice = device
        let pcFactory = RTCPeerConnectionFactory(
            encoderFactory: encoderFactory,
            decoderFactory: decoderFactory,
            audioDevice: device
        )
        #else
        let pcFactory = RTCPeerConnectionFactory(
            encoderFactory: encoderFactory,
            decoderFactory: decoderFactory
        )
        #endif
        self.factory = pcFactory

        let audioConstraints = RTCMediaConstraints(
            mandatoryConstraints: [
                "googEchoCancellation": kRTCMediaConstraintsValueFalse,
                "googAutoGainControl": kRTCMediaConstraintsValueFalse,
                "googNoiseSuppression": kRTCMediaConstraintsValueFalse,
                "googHighpassFilter": kRTCMediaConstraintsValueFalse,
                "googTypingNoiseDetection": kRTCMediaConstraintsValueFalse
            ],
            optionalConstraints: nil
        )
        self.sharedAudioSource = pcFactory.audioSource(with: audioConstraints)
        let vSource = pcFactory.videoSource()
        self.sharedVideoSource = vSource
        self.dummyCapturer = RTCVideoCapturer(delegate: vSource)
        let mSource = pcFactory.videoSource()
        self.sharedMapVideoSource = mSource
        self.mapDummyCapturer = RTCVideoCapturer(delegate: mSource)
        super.init()
    }

    func createSession(
        peerId: String,
        iceServers: [IceServerSpec],
        listener: RtcPeerSessionListener
    ) -> RtcPeerSession {
        AppleRtcPeerSession(
            peerId: peerId,
            iceServers: iceServers,
            listener: listener,
            factory: factory,
            sharedAudioSource: sharedAudioSource,
            sharedVideoSource: sharedVideoSource,
            sharedMapVideoSource: sharedMapVideoSource,
            signalQueue: signalQueue,
            ciContext: ciContext,
            onPeerAudioLevel: { [weak self] id, db in
                self?.onPeerAudioLevel?(id, db)
            },
            onVideoFrame: { [weak self] id, img in
                self?.onVideoFrame?(id, img)
            },
            onNetworkQualitySample: { [weak self] sample in
                self?.onNetworkQualitySample?(sample)
            }
        )
    }

    func availableCameras() -> [CameraDeviceOption] {
        #if os(iOS)
        var deviceTypes: [AVCaptureDevice.DeviceType] = [
            .builtInWideAngleCamera,
            .builtInUltraWideCamera,
            .builtInTelephotoCamera
        ]
        if #available(iOS 17.0, *) {
            deviceTypes.append(.external)
        }
        #else
        var deviceTypes: [AVCaptureDevice.DeviceType] = [.builtInWideAngleCamera]
        if #available(macOS 14.0, *) {
            deviceTypes.append(.external)
            deviceTypes.append(.continuityCamera)
        } else {
            deviceTypes.append(.externalUnknown)
        }
        #endif
        let discovery = AVCaptureDevice.DiscoverySession(
            deviceTypes: deviceTypes,
            mediaType: .video,
            position: .unspecified
        )
        let raw: [CameraDeviceOption] = discovery.devices.map { dev in
            let isBack: Bool = (dev.position == .back)
            var isExt: Bool = false
            #if os(iOS)
            if #available(iOS 17.0, *), dev.deviceType == .external {
                isExt = true
            }
            #else
            if #available(macOS 14.0, *) {
                if dev.deviceType == .external || dev.deviceType == .continuityCamera {
                    isExt = true
                }
            } else if dev.deviceType == .externalUnknown {
                isExt = true
            }
            #endif
            let isVirt = CameraDeviceRanker.isLikelyVirtualCamera(label: dev.localizedName, id: dev.uniqueID)
            if !isVirt && !isExt {
                isExt = CameraDeviceRanker.isLikelyUsbOrExternal(label: dev.localizedName, id: dev.uniqueID)
            }
            return CameraDeviceOption(
                id: dev.uniqueID,
                label: dev.localizedName,
                isBackFacing: isBack,
                isExternal: isExt,
                isVirtual: isVirt,
                capabilityCount: dev.formats.count
            )
        }
        #if os(iOS)
        return CameraDeviceRanker.rankForMapCam(raw, preferBackFacing: true)
        #else
        return CameraDeviceRanker.rankForMapCam(raw, preferBackFacing: false)
        #endif
    }

    func updateMapCamConfig(_ config: MapCamCalibrationConfig) {
        let clamped = config.clamped()
        cameraLock.lock()
        let prev = mapConfig
        mapConfig = clamped
        let running = mapCameraRunning
        let activeDev = mapCaptureDevice
        cameraLock.unlock()

        if running {
            if prev.cameraId != clamped.cameraId {
                mapCameraQueue.async { [weak self] in
                    self?.stopMapCameraLocked()
                    self?.startMapCameraLocked()
                }
            } else if let activeDev {
                mapCameraQueue.async { [weak self] in
                    self?.applyMapDeviceControlsLocked(activeDev, config: clamped)
                }
            }
        }
    }

    func setLocalCameraRunning(_ enabled: Bool) {
        if enabled {
            setMapCameraRunning(false)
        }
        cameraQueue.async { [weak self] in
            guard let self else { return }
            self.cameraLock.lock()
            let isRunning = self.cameraRunning
            self.cameraLock.unlock()

            if enabled && !isRunning {
                self.startCameraLocked()
            } else if !enabled && isRunning {
                self.stopCameraLocked()
            } else if !enabled {
                self.onVideoFrame?("local", nil)
            }
        }
    }

    func setMapCameraRunning(_ enabled: Bool) {
        if enabled {
            setLocalCameraRunning(false)
        }
        mapCameraQueue.async { [weak self] in
            guard let self else { return }
            self.cameraLock.lock()
            let isRunning = self.mapCameraRunning
            self.cameraLock.unlock()

            if enabled && !isRunning {
                self.startMapCameraLocked()
            } else if !enabled && isRunning {
                self.stopMapCameraLocked()
            } else if !enabled {
                self.onVideoFrame?("map_raw", nil)
                self.onVideoFrame?("map_local", nil)
            }
        }
    }

    private func startCameraLocked() {
        cameraLock.lock()
        defer { cameraLock.unlock() }
        if cameraRunning { return }

        #if os(iOS)
        let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
            ?? AVCaptureDevice.default(for: .video)
        #else
        let device = AVCaptureDevice.default(for: .video)
        #endif
        guard let device, let input = try? AVCaptureDeviceInput(device: device) else {
            return
        }

        let session = AVCaptureSession()
        session.beginConfiguration()
        if session.canSetSessionPreset(.hd1280x720) {
            session.sessionPreset = .hd1280x720
        } else if session.canSetSessionPreset(.medium) {
            session.sessionPreset = .medium
        }
        guard session.canAddInput(input) else {
            session.commitConfiguration()
            return
        }
        session.addInput(input)

        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [
            kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)
        ]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: cameraQueue)
        guard session.canAddOutput(output) else {
            session.commitConfiguration()
            return
        }
        session.addOutput(output)
        session.commitConfiguration()

        captureSession = session
        cameraRunning = true
        session.startRunning()
    }

    private func stopCameraLocked() {
        cameraLock.lock()
        let session = captureSession
        captureSession = nil
        cameraRunning = false
        cameraLock.unlock()

        session?.stopRunning()
        onVideoFrame?("local", nil)
    }

    private func startMapCameraLocked() {
        cameraLock.lock()
        if mapCameraRunning {
            cameraLock.unlock()
            onMapCameraStateChanged?(true, nil)
            return
        }
        let cfg = mapConfig
        cameraLock.unlock()

        let preferredId = CameraDeviceRanker.pickPreferredCameraId(
            availableCameras(),
            currentCameraId: cfg.cameraId,
            preferBackFacing: {
                #if os(iOS)
                return true
                #else
                return false
                #endif
            }()
        )

        #if os(iOS)
        let device = (preferredId.flatMap { AVCaptureDevice(uniqueID: $0) })
            ?? AVCaptureDevice(uniqueID: cfg.cameraId)
            ?? AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
            ?? AVCaptureDevice.default(for: .video)
        #else
        let device = (preferredId.flatMap { AVCaptureDevice(uniqueID: $0) })
            ?? AVCaptureDevice(uniqueID: cfg.cameraId)
            ?? AVCaptureDevice.default(for: .video)
        #endif
        guard let device, let input = try? AVCaptureDeviceInput(device: device) else {
            onMapCameraStateChanged?(false, "No selectable camera found. Check camera permissions or plug in a webcam.")
            return
        }

        let session = AVCaptureSession()
        session.beginConfiguration()
        if session.canSetSessionPreset(.hd1920x1080) {
            session.sessionPreset = .hd1920x1080
        } else if session.canSetSessionPreset(.hd1280x720) {
            session.sessionPreset = .hd1280x720
        } else if session.canSetSessionPreset(.medium) {
            session.sessionPreset = .medium
        }
        guard session.canAddInput(input) else {
            session.commitConfiguration()
            onMapCameraStateChanged?(false, "Unable to attach camera input (\(device.localizedName)).")
            return
        }
        session.addInput(input)

        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [
            kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)
        ]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: mapCameraQueue)
        guard session.canAddOutput(output) else {
            session.commitConfiguration()
            onMapCameraStateChanged?(false, "Unable to attach video output for \(device.localizedName).")
            return
        }
        session.addOutput(output)
        session.commitConfiguration()

        applyMapDeviceControlsLocked(device, config: cfg)

        cameraLock.lock()
        mapCaptureSession = session
        mapCaptureDevice = device
        mapVideoDataOutput = output
        mapCameraRunning = true
        cameraLock.unlock()

        session.startRunning()
        onMapCameraStateChanged?(true, nil)
    }

    private func stopMapCameraLocked() {
        cameraLock.lock()
        let session = mapCaptureSession
        mapCaptureSession = nil
        mapCaptureDevice = nil
        mapVideoDataOutput = nil
        mapCameraRunning = false
        mapPool = nil
        mapPoolWidth = 0
        mapPoolHeight = 0
        cameraLock.unlock()

        session?.stopRunning()
        onVideoFrame?("map_raw", nil)
        onVideoFrame?("map_local", nil)
        onMapCameraStateChanged?(false, nil)
    }

    private func applyMapDeviceControlsLocked(_ device: AVCaptureDevice, config: MapCamCalibrationConfig) {
        do {
            try device.lockForConfiguration()
            defer { device.unlockForConfiguration() }

            let desiredFocus: AVCaptureDevice.FocusMode = config.focusExposureLocked ? .locked : .continuousAutoFocus
            if device.isFocusModeSupported(desiredFocus) {
                device.focusMode = desiredFocus
            }
            let desiredExposure: AVCaptureDevice.ExposureMode = config.focusExposureLocked ? .locked : .continuousAutoExposure
            if device.isExposureModeSupported(desiredExposure) {
                device.exposureMode = desiredExposure
            }

            let target = Double(config.targetFps)
            let supportsTarget = device.activeFormat.videoSupportedFrameRateRanges.contains {
                target >= $0.minFrameRate - 0.1 && target <= $0.maxFrameRate + 0.1
            }
            if supportsTarget {
                let dur = CMTime(value: 1, timescale: CMTimeScale(config.targetFps))
                device.activeVideoMinFrameDuration = dur
                device.activeVideoMaxFrameDuration = dur
            }
        } catch {
            // Best-effort hardware camera control.
        }
    }

    private func borrowMapOutputPixelBuffer(width: Int, height: Int) -> CVPixelBuffer? {
        if mapPool == nil || mapPoolWidth != width || mapPoolHeight != height {
            var pool: CVPixelBufferPool?
            let attrs: [String: Any] = [
                kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA),
                kCVPixelBufferWidthKey as String: width,
                kCVPixelBufferHeightKey as String: height,
                kCVPixelBufferIOSurfacePropertiesKey as String: [:] as [String: Any]
            ]
            CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attrs as CFDictionary, &pool)
            mapPool = pool
            mapPoolWidth = width
            mapPoolHeight = height
        }
        guard let mapPool else { return nil }
        var pb: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, mapPool, &pb)
        return pb
    }

    func captureOutput(
        _ output: AVCaptureOutput,
        didOutput sampleBuffer: CMSampleBuffer,
        from connection: AVCaptureConnection
    ) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let seconds = CMTimeGetSeconds(pts)
        let tsNs = seconds.isFinite ? Int64(seconds * 1_000_000_000.0) : Int64(Date().timeIntervalSince1970 * 1_000_000_000.0)

        cameraLock.lock()
        let isMapOutput = (output === mapVideoDataOutput)
        let cfg = mapConfig
        cameraLock.unlock()

        if isMapOutput {
            let now = CFAbsoluteTimeGetCurrent()
            let srcImage = CIImage(cvPixelBuffer: pixelBuffer)
            if now - lastMapRawPreviewTime >= Self.previewIntervalSec {
                lastMapRawPreviewTime = now
                if let rawCg = Self.renderThumbnail(pixelBuffer: pixelBuffer, ciContext: ciContext, maxW: 640, maxH: 360) {
                    onVideoFrame?("map_raw", rawCg)
                }
            }
            if let warped = mapWarper.warpImage(
                srcImage,
                cornersNormalized: cfg.corners,
                targetMaxDim: cfg.targetMaxDim,
                aspectPreset: cfg.aspectPreset,
                quarterTurns: cfg.quarterTurns,
                enhanceMode: .original
            ) {
                let outW = max(16, Int(warped.extent.width.rounded()) & ~1)
                let outH = max(16, Int(warped.extent.height.rounded()) & ~1)
                if let dstBuffer = borrowMapOutputPixelBuffer(width: outW, height: outH) {
                    ciContext.render(warped, to: dstBuffer, bounds: CGRect(x: 0, y: 0, width: outW, height: outH), colorSpace: CGColorSpaceCreateDeviceRGB())
                    let rtcBuf = RTCCVPixelBuffer(pixelBuffer: dstBuffer)
                    let rtcFrame = RTCVideoFrame(buffer: rtcBuf, rotation: ._0, timeStampNs: tsNs)
                    sharedMapVideoSource.capturer(mapDummyCapturer, didCapture: rtcFrame)

                    if now - lastMapLocalPreviewTime >= Self.previewIntervalSec {
                        lastMapLocalPreviewTime = now
                        if let localCg = Self.renderThumbnail(pixelBuffer: dstBuffer, ciContext: ciContext, maxW: 640, maxH: 360) {
                            onVideoFrame?("map_local", localCg)
                        }
                    }
                }
            }
            return
        }

        let rtcBuf = RTCCVPixelBuffer(pixelBuffer: pixelBuffer)
        let rtcFrame = RTCVideoFrame(buffer: rtcBuf, rotation: ._0, timeStampNs: tsNs)
        sharedVideoSource.capturer(dummyCapturer, didCapture: rtcFrame)

        let now = CFAbsoluteTimeGetCurrent()
        if now - lastLocalPreviewTime >= Self.previewIntervalSec {
            lastLocalPreviewTime = now
            if let cg = Self.renderThumbnail(pixelBuffer: pixelBuffer, ciContext: ciContext) {
                onVideoFrame?("local", cg)
            }
        }
    }

    static func renderThumbnail(pixelBuffer: CVPixelBuffer, ciContext: CIContext, maxW: Double = 320.0, maxH: Double = 180.0) -> CGImage? {
        let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
        let w = ciImage.extent.width
        let h = ciImage.extent.height
        guard w >= 2, h >= 2 else { return nil }
        let scale = min(1.0, min(maxW / w, maxH / h))
        let scaled = scale < 0.99 ? ciImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale)) : ciImage
        return ciContext.createCGImage(scaled, from: scaled.extent)
    }

    static func renderThumbnail(i420: any RTCI420BufferProtocol, maxW: Double = 320.0, maxH: Double = 180.0) -> CGImage? {
        let srcW = Int(i420.width)
        let srcH = Int(i420.height)
        guard srcW >= 2, srcH >= 2 else { return nil }
        let scale = min(1.0, min(maxW / Double(srcW), maxH / Double(srcH)))
        let outW = max(16, Int((Double(srcW) * scale).rounded()))
        let outH = max(16, Int((Double(srcH) * scale).rounded()))
        var rgba = [UInt8](repeating: 255, count: outW * outH * 4)

        let yPtr = i420.dataY
        let uPtr = i420.dataU
        let vPtr = i420.dataV
        let strideY = Int(i420.strideY)
        let strideU = Int(i420.strideU)
        let strideV = Int(i420.strideV)

        for dy in 0..<outH {
            let sy = (dy * srcH) / outH
            let yRow = sy * strideY
            let uRow = (sy >> 1) * strideU
            let vRow = (sy >> 1) * strideV
            let outRow = dy * outW * 4
            for dx in 0..<outW {
                let sx = (dx * srcW) / outW
                let yVal = Int(yPtr[yRow + sx]) - 16
                let uVal = Int(uPtr[uRow + (sx >> 1)]) - 128
                let vVal = Int(vPtr[vRow + (sx >> 1)]) - 128
                let yScaled = 298 * max(0, yVal)
                let r = max(0, min(255, (yScaled + 409 * vVal + 128) >> 8))
                let g = max(0, min(255, (yScaled - 100 * uVal - 208 * vVal + 128) >> 8))
                let b = max(0, min(255, (yScaled + 516 * uVal + 128) >> 8))
                let p = outRow + dx * 4
                rgba[p + 0] = UInt8(r)
                rgba[p + 1] = UInt8(g)
                rgba[p + 2] = UInt8(b)
                rgba[p + 3] = 255
            }
        }

        let data = Data(rgba)
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(
            width: outW,
            height: outH,
            bitsPerComponent: 8,
            bitsPerPixel: 32,
            bytesPerRow: outW * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
            provider: provider,
            decode: nil,
            shouldInterpolate: true,
            intent: .defaultIntent
        )
    }

    deinit {
        stopMapCameraLocked()
        stopCameraLocked()
        #if os(iOS)
        _ = audioDevice.terminateDevice()
        #endif
    }
}

private final class AppleVideoFrameRenderer: NSObject, RTCVideoRenderer {
    private let ciContext: CIContext
    private let maxW: Double
    private let maxH: Double
    private let onImage: (CGImage) -> Void
    private var lastRenderTime: CFTimeInterval = 0

    init(ciContext: CIContext, maxW: Double = 320.0, maxH: Double = 180.0, onImage: @escaping (CGImage) -> Void) {
        self.ciContext = ciContext
        self.maxW = maxW
        self.maxH = maxH
        self.onImage = onImage
        super.init()
    }

    func setSize(_ size: CGSize) {}

    func renderFrame(_ frame: RTCVideoFrame?) {
        guard let frame else { return }
        let now = CFAbsoluteTimeGetCurrent()
        if now - lastRenderTime < 0.042 { return }
        lastRenderTime = now

        if let cvBuf = frame.buffer as? RTCCVPixelBuffer {
            if let cg = AppleWebRtcEngine.renderThumbnail(pixelBuffer: cvBuf.pixelBuffer, ciContext: ciContext, maxW: maxW, maxH: maxH) {
                onImage(cg)
            }
        } else {
            let i420 = frame.buffer.toI420()
            if let cg = AppleWebRtcEngine.renderThumbnail(i420: i420, maxW: maxW, maxH: maxH) {
                onImage(cg)
            }
        }
    }
}

private final class AppleRtcPeerSession: NSObject, RtcPeerSession, RTCPeerConnectionDelegate, RTCDataChannelDelegate {
    private let peerId: String
    private weak var listener: RtcPeerSessionListener?
    private let signalQueue: DispatchQueue
    private let ciContext: CIContext
    private let onPeerAudioLevel: (String, Float) -> Void
    private let onVideoFrame: (String, CGImage?) -> Void
    private let onNetworkQualitySample: (NetworkQualitySample) -> Void

    private var peerConnection: RTCPeerConnection?
    private let localAudioTrack: RTCAudioTrack
    private let localVideoTrack: RTCVideoTrack
    private let localMapVideoTrack: RTCVideoTrack
    private var audioSender: RTCRtpSender?
    private var videoSender: RTCRtpSender?
    private var mapVideoSender: RTCRtpSender?
    private var remoteAudioTrack: RTCAudioTrack?
    private var remoteVideoTrack: RTCAudioTrackOrVideoTrackHolder?
    private var remoteMapVideoTrack: RTCAudioTrackOrVideoTrackHolder?
    private var remoteAudioReceiver: RTCRtpReceiver?
    private var prevPacketsLost: Int64 = -1

    private let lock = NSLock()
    private var closed = false
    private var initialized = false
    private var pendingIceRestart = false
    private var allowReceiveAudio = true
    private var receiveGain: Float = 1.0
    private var statsTimer: DispatchSourceTimer?
    private var ephemeralChannel: RTCDataChannel?
    private var stateChannel: RTCDataChannel?

    private final class RTCAudioTrackOrVideoTrackHolder {
        let track: RTCVideoTrack
        let renderer: AppleVideoFrameRenderer
        init(track: RTCVideoTrack, renderer: AppleVideoFrameRenderer) {
            self.track = track
            self.renderer = renderer
        }
    }

    init(
        peerId: String,
        iceServers: [IceServerSpec],
        listener: RtcPeerSessionListener,
        factory: RTCPeerConnectionFactory,
        sharedAudioSource: RTCAudioSource,
        sharedVideoSource: RTCVideoSource,
        sharedMapVideoSource: RTCVideoSource,
        signalQueue: DispatchQueue,
        ciContext: CIContext,
        onPeerAudioLevel: @escaping (String, Float) -> Void,
        onVideoFrame: @escaping (String, CGImage?) -> Void,
        onNetworkQualitySample: @escaping (NetworkQualitySample) -> Void
    ) {
        self.peerId = peerId
        self.listener = listener
        self.signalQueue = signalQueue
        self.ciContext = ciContext
        self.onPeerAudioLevel = onPeerAudioLevel
        self.onVideoFrame = onVideoFrame
        self.onNetworkQualitySample = onNetworkQualitySample
        self.localAudioTrack = factory.audioTrack(with: sharedAudioSource, trackId: "tabletalk-mic-\(peerId)")
        self.localVideoTrack = factory.videoTrack(with: sharedVideoSource, trackId: "tabletalk-cam-\(peerId)")
        self.localVideoTrack.isEnabled = false
        self.localMapVideoTrack = factory.videoTrack(with: sharedMapVideoSource, trackId: "tabletalk-map-\(peerId)")
        self.localMapVideoTrack.isEnabled = false
        super.init()

        let rtcServers: [RTCIceServer] = iceServers.compactMap { spec in
            guard !spec.urls.isEmpty else { return nil }
            return RTCIceServer(urlStrings: spec.urls, username: spec.username, credential: spec.credential)
        }
        let config = RTCConfiguration()
        config.iceServers = rtcServers
        config.sdpSemantics = .unifiedPlan
        config.continualGatheringPolicy = .gatherContinually

        let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        let pc = factory.peerConnection(with: config, constraints: constraints, delegate: self)
        self.peerConnection = pc
        self.audioSender = pc?.add(localAudioTrack, streamIds: ["tabletalk-voip"])
        applyAudioFirstPriority()
        self.videoSender = pc?.add(localVideoTrack, streamIds: ["tabletalk-voip"])
        self.mapVideoSender = pc?.add(localMapVideoTrack, streamIds: ["tabletalk-map"])

        let ephCfg = RTCDataChannelConfiguration()
        ephCfg.isOrdered = false
        ephCfg.maxRetransmits = 0
        ephCfg.isNegotiated = true
        ephCfg.channelId = 0
        if let dc = pc?.dataChannel(forLabel: VoipMeshCoordinator.mapEphemeralChannel, configuration: ephCfg) {
            self.ephemeralChannel = dc
            dc.delegate = self
        }

        let stateCfg = RTCDataChannelConfiguration()
        stateCfg.isOrdered = true
        stateCfg.isNegotiated = true
        stateCfg.channelId = 1
        if let dc = pc?.dataChannel(forLabel: VoipMeshCoordinator.mapStateChannel, configuration: stateCfg) {
            self.stateChannel = dc
            dc.delegate = self
        }

        lock.lock()
        initialized = true
        lock.unlock()
    }

    func sendDataChannelMessage(channelLabel: String, payload: String) -> Bool {
        lock.lock()
        let isClosed = closed
        let dc: RTCDataChannel? = {
            if channelLabel == VoipMeshCoordinator.mapEphemeralChannel { return ephemeralChannel }
            if channelLabel == VoipMeshCoordinator.mapStateChannel { return stateChannel }
            return nil
        }()
        lock.unlock()
        guard !isClosed, let dc, dc.readyState == .open, let data = payload.data(using: .utf8) else {
            return false
        }
        return dc.sendData(RTCDataBuffer(data: data, isBinary: false))
    }

    func isDataChannelOpen(channelLabel: String) -> Bool {
        lock.lock()
        let isClosed = closed
        let dc: RTCDataChannel? = {
            if channelLabel == VoipMeshCoordinator.mapEphemeralChannel { return ephemeralChannel }
            if channelLabel == VoipMeshCoordinator.mapStateChannel { return stateChannel }
            return nil
        }()
        lock.unlock()
        return !isClosed && (dc?.readyState == .open)
    }

    deinit {
        close()
    }

    private func applyAudioFirstPriority() {
        guard let sender = audioSender else { return }
        let params = sender.parameters
        for enc in params.encodings {
            enc.bitratePriority = 4.0
            enc.networkPriority = .high
            enc.maxBitrateBps = NSNumber(value: 96_000)
        }
        sender.parameters = params
    }

    func configureMedia(sendAudio: Bool, receiveAudio: Bool, sendVideo: Bool) {
        lock.lock()
        let isClosed = closed
        allowReceiveAudio = receiveAudio
        let gain = receiveGain
        let remoteTrack = remoteAudioTrack
        lock.unlock()
        if isClosed { return }

        localAudioTrack.isEnabled = sendAudio
        localVideoTrack.isEnabled = sendVideo
        remoteTrack?.isEnabled = receiveAudio
        remoteTrack?.source.volume = receiveAudio ? Double(gain) : 0.0
    }

    func applyVideoEncodingProfile(tier: VideoQualityTier, active: Bool) {
        lock.lock()
        let isClosed = closed
        let sender = videoSender
        lock.unlock()
        if isClosed { return }

        let videoOn = active && tier != .paused
        localVideoTrack.isEnabled = videoOn
        guard let sender else { return }

        let params = sender.parameters
        for enc in params.encodings {
            enc.isActive = videoOn
            enc.bitratePriority = 0.5
            enc.networkPriority = .low
            enc.maxBitrateBps = NSNumber(value: max(64_000, tier.maxBitrateBps))
            enc.maxFramerate = NSNumber(value: max(10, tier.maxFps))
            enc.scaleResolutionDownBy = NSNumber(value: tier.scaleDownBy)
        }
        sender.parameters = params
    }

    func applyMapVideoProfile(active: Bool, maxFps: Int, maxBitrateBps: Int) {
        lock.lock()
        let isClosed = closed
        let sender = mapVideoSender
        lock.unlock()
        if isClosed { return }

        localMapVideoTrack.isEnabled = active
        guard let sender else { return }

        let clampedFps = max(15, min(24, maxFps))
        let params = sender.parameters
        for enc in params.encodings {
            enc.isActive = active
            enc.bitratePriority = 1.5
            enc.networkPriority = .medium
            enc.maxBitrateBps = NSNumber(value: max(150_000, maxBitrateBps))
            enc.maxFramerate = NSNumber(value: clampedFps)
            enc.scaleResolutionDownBy = NSNumber(value: 1.0)
        }
        sender.parameters = params
    }

    func createOffer() -> SessionDescription? {
        guard let pc = activePeerConnection() else { return nil }
        lock.lock()
        let restart = pendingIceRestart
        pendingIceRestart = false
        lock.unlock()

        var mandatory: [String: String] = [
            kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
            kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueTrue
        ]
        if restart {
            mandatory[kRTCMediaConstraintsIceRestart] = kRTCMediaConstraintsValueTrue
        }
        let constraints = RTCMediaConstraints(mandatoryConstraints: mandatory, optionalConstraints: nil)
        let sem = DispatchSemaphore(value: 0)
        var result: SessionDescription?
        pc.offer(for: constraints) { sdp, _ in
            if let sdp {
                let t: SdpType = (sdp.type == .answer) ? .answer : .offer
                result = SessionDescription(type: t, sdp: sdp.sdp)
            }
            sem.signal()
        }
        _ = sem.wait(timeout: .now() + 3.0)
        return result
    }

    func createAnswer() -> SessionDescription? {
        guard let pc = activePeerConnection() else { return nil }
        let constraints = RTCMediaConstraints(
            mandatoryConstraints: [
                kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
                kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueTrue
            ],
            optionalConstraints: nil
        )
        let sem = DispatchSemaphore(value: 0)
        var result: SessionDescription?
        pc.answer(for: constraints) { sdp, _ in
            if let sdp {
                let t: SdpType = (sdp.type == .answer) ? .answer : .offer
                result = SessionDescription(type: t, sdp: sdp.sdp)
            }
            sem.signal()
        }
        _ = sem.wait(timeout: .now() + 3.0)
        return result
    }

    func setLocalDescription(_ sdp: SessionDescription) {
        guard let pc = activePeerConnection() else { return }
        let rtcType: RTCSdpType = (sdp.type == .answer) ? .answer : .offer
        let rtcSdp = RTCSessionDescription(type: rtcType, sdp: sdp.sdp)
        let sem = DispatchSemaphore(value: 0)
        pc.setLocalDescription(rtcSdp) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func setRemoteDescription(_ sdp: SessionDescription) {
        guard let pc = activePeerConnection() else { return }
        let rtcType: RTCSdpType = (sdp.type == .answer) ? .answer : .offer
        let rtcSdp = RTCSessionDescription(type: rtcType, sdp: sdp.sdp)
        let sem = DispatchSemaphore(value: 0)
        pc.setRemoteDescription(rtcSdp) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func rollbackLocalDescription() {
        guard let pc = activePeerConnection() else { return }
        let rollback = RTCSessionDescription(type: .rollback, sdp: "")
        let sem = DispatchSemaphore(value: 0)
        pc.setLocalDescription(rollback) { _ in sem.signal() }
        _ = sem.wait(timeout: .now() + 3.0)
    }

    func addIceCandidate(_ candidate: IceCandidateSpec) {
        guard let pc = activePeerConnection() else { return }
        let rtcCandidate = RTCIceCandidate(
            sdp: candidate.candidate,
            sdpMLineIndex: Int32(candidate.sdpMLineIndex),
            sdpMid: candidate.sdpMid
        )
        pc.add(rtcCandidate) { _ in }
    }

    func setReceiveAudioGain(_ gain: Float) {
        let clamped = max(0.0, min(2.0, gain))
        lock.lock()
        receiveGain = clamped
        let allow = allowReceiveAudio
        let track = remoteAudioTrack
        lock.unlock()
        track?.source.volume = allow ? Double(clamped) : 0.0
    }

    func restartIce() {
        guard let pc = activePeerConnection() else { return }
        lock.lock()
        pendingIceRestart = true
        lock.unlock()
        pc.restartIce()
    }

    func close() {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        closed = true
        let timer = statsTimer
        statsTimer = nil
        let pc = peerConnection
        peerConnection = nil
        let vHolder = remoteVideoTrack
        remoteVideoTrack = nil
        let mHolder = remoteMapVideoTrack
        remoteMapVideoTrack = nil
        remoteAudioTrack = nil
        remoteAudioReceiver = nil
        let ephDc = ephemeralChannel
        let stateDc = stateChannel
        ephemeralChannel = nil
        stateChannel = nil
        lock.unlock()

        ephDc?.delegate = nil
        ephDc?.close()
        stateDc?.delegate = nil
        stateDc?.close()

        if let vHolder {
            vHolder.track.remove(vHolder.renderer)
        }
        if let mHolder {
            mHolder.track.remove(mHolder.renderer)
        }
        onVideoFrame(peerId, nil)
        onVideoFrame("map:\(peerId)", nil)
        timer?.cancel()
        pc?.close()
    }

    // MARK: - RTCPeerConnectionDelegate

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {
        if let audio = stream.audioTracks.first {
            attachRemoteAudioTrack(audio, receiver: nil)
        }
        for video in stream.videoTracks {
            attachRemoteVideoTrack(video, streamIds: [stream.streamId])
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}

    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {
        lock.lock()
        let ok = !closed && initialized
        lock.unlock()
        guard ok else { return }
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onNegotiationNeeded(peerId: id)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCPeerConnectionState) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        if isClosed { return }

        let mapped: PeerConnectionState
        switch newState {
        case .new: mapped = .new
        case .connecting: mapped = .connecting
        case .connected: mapped = .connected
        case .disconnected: mapped = .disconnected
        case .failed: mapped = .failed
        case .closed: mapped = .closed
        @unknown default: mapped = .connecting
        }

        if mapped == .connected {
            startStatsMetering()
        } else if mapped == .closed || mapped == .failed {
            stopStatsMetering()
        }

        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onConnectionStateChanged(peerId: id, state: mapped)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        if isClosed { return }

        let spec = IceCandidateSpec(
            sdpMid: candidate.sdpMid ?? "0",
            sdpMLineIndex: Int(candidate.sdpMLineIndex),
            candidate: candidate.sdp
        )
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onLocalIceCandidate(peerId: id, candidate: spec)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {
        let label = dataChannel.label
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        if label == VoipMeshCoordinator.mapEphemeralChannel {
            ephemeralChannel = dataChannel
        } else if label == VoipMeshCoordinator.mapStateChannel {
            stateChannel = dataChannel
        }
        lock.unlock()
        dataChannel.delegate = self
        if dataChannel.readyState == .open {
            let id = peerId
            signalQueue.async { [weak self] in
                self?.listener?.onDataChannelOpen(peerId: id, channelLabel: label)
            }
        }
    }

    // MARK: - RTCDataChannelDelegate

    func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        guard !isClosed, dataChannel.readyState == .open else { return }
        let label = dataChannel.label
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onDataChannelOpen(peerId: id, channelLabel: label)
        }
    }

    func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        lock.lock()
        let isClosed = closed
        lock.unlock()
        guard !isClosed, let text = String(data: buffer.data, encoding: .utf8) else { return }
        let label = dataChannel.label
        let id = peerId
        signalQueue.async { [weak self] in
            self?.listener?.onDataChannelMessage(peerId: id, channelLabel: label, payload: text)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didStartReceivingOn transceiver: RTCRtpTransceiver) {
        if let audio = transceiver.receiver.track as? RTCAudioTrack {
            attachRemoteAudioTrack(audio, receiver: transceiver.receiver)
        } else if let video = transceiver.receiver.track as? RTCVideoTrack {
            attachRemoteVideoTrack(video, streamIds: [])
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
        let streamIds = mediaStreams.map { $0.streamId }
        if let audio = rtpReceiver.track as? RTCAudioTrack {
            attachRemoteAudioTrack(audio, receiver: rtpReceiver)
        } else if let video = rtpReceiver.track as? RTCVideoTrack {
            attachRemoteVideoTrack(video, streamIds: streamIds)
        }
    }

    private func attachRemoteAudioTrack(_ track: RTCAudioTrack, receiver: RTCRtpReceiver?) {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        remoteAudioTrack = track
        if let receiver {
            remoteAudioReceiver = receiver
        }
        let allow = allowReceiveAudio
        let gain = receiveGain
        lock.unlock()

        track.isEnabled = allow
        track.source.volume = allow ? Double(gain) : 0.0
    }

    private func attachRemoteVideoTrack(_ track: RTCVideoTrack, streamIds: [String]) {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        let isMapTrack = streamIds.contains("tabletalk-map") ||
            track.trackId.hasPrefix("tabletalk-map-") ||
            (remoteVideoTrack != nil && remoteVideoTrack?.track !== track && !streamIds.contains("tabletalk-voip"))

        if isMapTrack {
            if remoteMapVideoTrack?.track === track {
                lock.unlock()
                return
            }
            var staleFaceHolder: RTCAudioTrackOrVideoTrackHolder? = nil
            if remoteVideoTrack?.track === track {
                staleFaceHolder = remoteVideoTrack
                remoteVideoTrack = nil
            }
            let oldHolder = remoteMapVideoTrack
            let peerKey = peerId
            let renderer = AppleVideoFrameRenderer(ciContext: ciContext, maxW: 960.0, maxH: 540.0) { [weak self] img in
                guard let self else { return }
                self.onVideoFrame("map:\(peerKey)", img)
            }
            let holder = RTCAudioTrackOrVideoTrackHolder(track: track, renderer: renderer)
            remoteMapVideoTrack = holder
            lock.unlock()

            if let staleFaceHolder {
                staleFaceHolder.track.remove(staleFaceHolder.renderer)
                onVideoFrame(peerKey, nil)
            }
            if let oldHolder {
                oldHolder.track.remove(oldHolder.renderer)
            }
            track.isEnabled = true
            track.add(renderer)
            return
        }

        if remoteVideoTrack?.track === track || remoteMapVideoTrack?.track === track {
            lock.unlock()
            return
        }
        let oldHolder = remoteVideoTrack
        let renderer = AppleVideoFrameRenderer(ciContext: ciContext) { [weak self] img in
            guard let self else { return }
            self.onVideoFrame(self.peerId, img)
        }
        let holder = RTCAudioTrackOrVideoTrackHolder(track: track, renderer: renderer)
        remoteVideoTrack = holder
        lock.unlock()

        if let oldHolder {
            oldHolder.track.remove(oldHolder.renderer)
        }
        track.isEnabled = true
        track.add(renderer)
    }

    private func startStatsMetering() {
        lock.lock()
        if closed || statsTimer != nil {
            lock.unlock()
            return
        }
        let timer = DispatchSource.makeTimerSource(queue: signalQueue)
        timer.schedule(deadline: .now() + .milliseconds(250), repeating: .milliseconds(500))
        timer.setEventHandler { [weak self] in
            self?.pollAudioAndNetworkStats()
        }
        statsTimer = timer
        lock.unlock()
        timer.resume()
    }

    private func stopStatsMetering() {
        lock.lock()
        let timer = statsTimer
        statsTimer = nil
        lock.unlock()
        timer?.cancel()
    }

    private func pollAudioAndNetworkStats() {
        lock.lock()
        let pc = peerConnection
        let recv = remoteAudioReceiver
        let isClosed = closed
        lock.unlock()
        guard !isClosed, let pc else { return }

        if let recv {
            pc.statistics(for: recv) { [weak self] report in
                guard let self else { return }
                var bestLevel = 0.0
                for stat in report.statistics.values where stat.type == "inbound-rtp" || stat.type == "media-source" {
                    if let level = (stat.values["audioLevel"] as? NSNumber)?.doubleValue {
                        bestLevel = max(bestLevel, level)
                    }
                }
                let db = Float(max(-85.0, min(0.0, 20.0 * log10(bestLevel + 1e-5))))
                self.onPeerAudioLevel(self.peerId, db)
            }
        }

        pc.statistics { [weak self] report in
            guard let self else { return }
            var outBps = 950_000
            var rttMs = 40
            var lossPct: Float = 0.0
            for stat in report.statistics.values {
                if stat.type == "candidate-pair" {
                    let stateStr = stat.values["state"] as? String
                    let nominated = (stat.values["nominated"] as? NSNumber)?.boolValue ?? false
                    if stateStr == "succeeded" || nominated {
                        if let br = (stat.values["availableOutgoingBitrate"] as? NSNumber)?.intValue {
                            outBps = br
                        }
                        if let rtt = (stat.values["currentRoundTripTime"] as? NSNumber)?.doubleValue {
                            rttMs = Int((rtt * 1000.0).rounded())
                        }
                    }
                } else if stat.type == "remote-inbound-rtp" {
                    let lost = (stat.values["packetsLost"] as? NSNumber)?.int64Value ?? -1
                    let recvPkts = (stat.values["packetsReceived"] as? NSNumber)?.int64Value ?? 0
                    if lost >= 0, self.prevPacketsLost >= 0, recvPkts > 0 {
                        let deltaLost = max(Int64(0), lost - self.prevPacketsLost)
                        lossPct = (Float(deltaLost) / Float(max(Int64(1), recvPkts + deltaLost))) * 100.0
                    }
                    if lost >= 0 { self.prevPacketsLost = lost }
                    if let rtt = (stat.values["roundTripTime"] as? NSNumber)?.doubleValue {
                        rttMs = Int((rtt * 1000.0).rounded())
                    }
                }
            }
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
            self.onNetworkQualitySample(
                NetworkQualitySample(
                    availableOutgoingBitrateBps: outBps,
                    packetLossPercent: lossPct,
                    rttMs: rttMs,
                    timestampMs: nowMs
                )
            )
        }
    }

    private func activePeerConnection() -> RTCPeerConnection? {
        lock.lock()
        defer { lock.unlock() }
        return closed ? nil : peerConnection
    }
}
