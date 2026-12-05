#if os(iOS)
import AudioToolbox
import CoreAudio
import Darwin
import Foundation
import WebRTC

/// Custom WebRTC `RTCAudioDevice` bridging TableTalk's lock-free C++ full-duplex rings
/// (`popVoipNearEndTx` and `pushVoipFarEndSamples`) on iOS and macOS at 48 kHz mono, 10 ms/tick.
///
/// WebRTC requires `deliverRecordedData` and `getPlayoutData` to execute consistently on the same
/// OS thread until interrupted, so we run a single dedicated `Foundation.Thread` while playout
/// or recording is active and notify the delegate if that worker stops.
final class TableTalkRtcAudioDevice: NSObject, RTCAudioDevice {
    static let sampleRate: Double = 48000.0
    static let chunkFrames: Int = 480
    static let channels: Int = 1

    private let popNearEndTx: (UnsafeMutablePointer<Float>, UInt32) -> UInt32
    private let pushFarEndRx: (UnsafePointer<Float>, UInt32) -> UInt32

    private let stateLock = NSLock()
    private var delegateRef: RTCAudioDeviceDelegate?
    private var playoutInitialized = false
    private var recordingInitialized = false
    private var playing = false
    private var recording = false
    private var ioThread: Thread?
    private var ioRunning = false

    init(
        popNearEndTx: @escaping (UnsafeMutablePointer<Float>, UInt32) -> UInt32,
        pushFarEndRx: @escaping (UnsafePointer<Float>, UInt32) -> UInt32
    ) {
        self.popNearEndTx = popNearEndTx
        self.pushFarEndRx = pushFarEndRx
        super.init()
    }

    deinit {
        _ = terminateDevice()
    }

    var deviceInputSampleRate: Double { Self.sampleRate }
    var inputIOBufferDuration: TimeInterval { 0.01 }
    var inputNumberOfChannels: Int { Self.channels }
    var inputLatency: TimeInterval { 0.01 }

    var deviceOutputSampleRate: Double { Self.sampleRate }
    var outputIOBufferDuration: TimeInterval { 0.01 }
    var outputNumberOfChannels: Int { Self.channels }
    var outputLatency: TimeInterval { 0.01 }

    var isInitialized: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return delegateRef != nil
    }

    func initialize(with delegate: RTCAudioDeviceDelegate) -> Bool {
        stateLock.lock()
        delegateRef = delegate
        stateLock.unlock()
        return true
    }

    func terminateDevice() -> Bool {
        stateLock.lock()
        playing = false
        recording = false
        playoutInitialized = false
        recordingInitialized = false
        let del = delegateRef
        delegateRef = nil
        stateLock.unlock()

        stopWorkerIfNeeded(delegate: del)
        return true
    }

    var isPlayoutInitialized: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return playoutInitialized
    }

    func initializePlayout() -> Bool {
        stateLock.lock()
        let ok = delegateRef != nil
        if ok { playoutInitialized = true }
        stateLock.unlock()
        return ok
    }

    var isPlaying: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return playing
    }

    func startPlayout() -> Bool {
        stateLock.lock()
        guard delegateRef != nil else {
            stateLock.unlock()
            return false
        }
        playoutInitialized = true
        playing = true
        stateLock.unlock()
        updateWorkerState()
        return true
    }

    func stopPlayout() -> Bool {
        stateLock.lock()
        playing = false
        stateLock.unlock()
        updateWorkerState()
        return true
    }

    var isRecordingInitialized: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return recordingInitialized
    }

    func initializeRecording() -> Bool {
        stateLock.lock()
        let ok = delegateRef != nil
        if ok { recordingInitialized = true }
        stateLock.unlock()
        return ok
    }

    var isRecording: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return recording
    }

    func startRecording() -> Bool {
        stateLock.lock()
        guard delegateRef != nil else {
            stateLock.unlock()
            return false
        }
        recordingInitialized = true
        recording = true
        stateLock.unlock()
        updateWorkerState()
        return true
    }

    func stopRecording() -> Bool {
        stateLock.lock()
        recording = false
        stateLock.unlock()
        updateWorkerState()
        return true
    }

    private func updateWorkerState() {
        stateLock.lock()
        let shouldRun = (delegateRef != nil) && (playing || recording)
        let alreadyRunning = ioRunning
        let del = delegateRef
        stateLock.unlock()

        if shouldRun && !alreadyRunning {
            startWorker()
        } else if !shouldRun && alreadyRunning {
            stopWorkerIfNeeded(delegate: del)
        }
    }

    private func startWorker() {
        stateLock.lock()
        guard !ioRunning else {
            stateLock.unlock()
            return
        }
        ioRunning = true
        let thread = Thread { [weak self] in
            self?.runAudioPumpLoop()
        }
        thread.name = "TableTalk-WebRTC-AudioThread"
        thread.qualityOfService = .userInteractive
        ioThread = thread
        stateLock.unlock()
        thread.start()
    }

    private func stopWorkerIfNeeded(delegate: RTCAudioDeviceDelegate?) {
        stateLock.lock()
        let thread = ioThread
        ioRunning = false
        ioThread = nil
        stateLock.unlock()

        if let thread, thread !== Thread.current {
            for _ in 0..<50 where !thread.isFinished {
                usleep(5000)
            }
        }
        if let delegate {
            delegate.dispatchAsync {
                delegate.notifyAudioInputInterrupted()
                delegate.notifyAudioOutputInterrupted()
            }
        }
    }

    private func runAudioPumpLoop() {
        let frames = Self.chunkFrames
        let byteSize = UInt32(frames * Self.channels * MemoryLayout<Int16>.size)
        var txFloat = [Float](repeating: 0, count: frames)
        var txPcm = [Int16](repeating: 0, count: frames)
        var rxPcm = [Int16](repeating: 0, count: frames)
        var rxFloat = [Float](repeating: 0, count: frames)

        var timebase = mach_timebase_info_data_t()
        mach_timebase_info(&timebase)
        let tickNs: UInt64 = 10_000_000
        var nextDeadlineNs = Self.nowNanos(timebase: timebase)
        var samplePosition: Double = 0

        while true {
            stateLock.lock()
            let keepGoing = ioRunning
            let del = delegateRef
            let doRecord = recording
            let doPlay = playing
            stateLock.unlock()

            if !keepGoing || del == nil { break }
            guard let delegate = del else { break }

            var ts = AudioTimeStamp()
            ts.mSampleTime = samplePosition
            ts.mFlags = .sampleTimeValid
            samplePosition += Double(frames)

            if doRecord {
                let popped = txFloat.withUnsafeMutableBufferPointer { buf -> UInt32 in
                    guard let base = buf.baseAddress else { return 0 }
                    return popNearEndTx(base, UInt32(frames))
                }
                let count = Int(popped)
                for i in 0..<frames {
                    let s = i < count && txFloat[i].isFinite ? max(-1.0, min(1.0, txFloat[i])) : 0.0
                    txPcm[i] = Int16((s * 32767.0).rounded())
                }
                var flags: AudioUnitRenderActionFlags = []
                txPcm.withUnsafeMutableBufferPointer { pcmBuf in
                    var abl = AudioBufferList(
                        mNumberBuffers: 1,
                        mBuffers: AudioBuffer(
                            mNumberChannels: UInt32(Self.channels),
                            mDataByteSize: byteSize,
                            mData: pcmBuf.baseAddress
                        )
                    )
                    _ = delegate.deliverRecordedData(&flags, &ts, 1, UInt32(frames), &abl, nil, nil)
                }
            }

            if doPlay {
                var flags: AudioUnitRenderActionFlags = []
                let status = rxPcm.withUnsafeMutableBufferPointer { pcmBuf -> OSStatus in
                    var abl = AudioBufferList(
                        mNumberBuffers: 1,
                        mBuffers: AudioBuffer(
                            mNumberChannels: UInt32(Self.channels),
                            mDataByteSize: byteSize,
                            mData: pcmBuf.baseAddress
                        )
                    )
                    return delegate.getPlayoutData(&flags, &ts, 0, UInt32(frames), &abl)
                }
                if status == noErr && !flags.contains(.unitRenderAction_OutputIsSilence) {
                    for i in 0..<frames {
                        rxFloat[i] = Float(rxPcm[i]) / 32768.0
                    }
                    rxFloat.withUnsafeBufferPointer { buf in
                        if let base = buf.baseAddress {
                            _ = pushFarEndRx(base, UInt32(frames))
                        }
                    }
                } else {
                    for i in 0..<frames { rxFloat[i] = 0 }
                    rxFloat.withUnsafeBufferPointer { buf in
                        if let base = buf.baseAddress {
                            _ = pushFarEndRx(base, UInt32(frames))
                        }
                    }
                }
            }

            nextDeadlineNs &+= tickNs
            let nowNs = Self.nowNanos(timebase: timebase)
            if nextDeadlineNs > nowNs {
                let waitUs = UInt32(min(20_000, (nextDeadlineNs - nowNs) / 1000))
                if waitUs > 50 {
                    usleep(waitUs)
                }
            } else if nowNs - nextDeadlineNs > 40_000_000 {
                nextDeadlineNs = nowNs
            }
        }
    }

    private static func nowNanos(timebase: mach_timebase_info_data_t) -> UInt64 {
        let denom = max(1, UInt64(timebase.denom))
        return (mach_absolute_time() * UInt64(timebase.numer)) / denom
    }
}
#endif
