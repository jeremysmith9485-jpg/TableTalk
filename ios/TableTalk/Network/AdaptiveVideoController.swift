import Foundation

enum VideoQualityTier: String, Equatable, CaseIterable {
    case hd720p = "720p"
    case sd360p = "360p"
    case low180p = "180p"
    case paused = "Paused (Audio Priority)"

    var label: String { rawValue }

    var width: Int {
        switch self {
        case .hd720p: return 1280
        case .sd360p: return 640
        case .low180p: return 320
        case .paused: return 0
        }
    }

    var height: Int {
        switch self {
        case .hd720p: return 720
        case .sd360p: return 360
        case .low180p: return 180
        case .paused: return 0
        }
    }

    var maxFps: Int {
        switch self {
        case .hd720p: return 24
        case .sd360p: return 20
        case .low180p: return 15
        case .paused: return 0
        }
    }

    var maxBitrateBps: Int {
        switch self {
        case .hd720p: return 900_000
        case .sd360p: return 360_000
        case .low180p: return 140_000
        case .paused: return 0
        }
    }

    var scaleDownBy: Double {
        switch self {
        case .hd720p: return 1.0
        case .sd360p: return 2.0
        case .low180p, .paused: return 4.0
        }
    }
}

struct NetworkQualitySample: Equatable {
    let availableOutgoingBitrateBps: Int
    let packetLossPercent: Float
    let rttMs: Int
    let timestampMs: Int64
}

struct AdaptiveVideoDecision: Equatable {
    let tier: VideoQualityTier
    let videoActive: Bool
    var audioPriorityMultiplier: Double = 4.0
    let reason: String
}

/// Swift mirror of `AdaptiveVideoController.kt` enforcing Audio-First bitrate priority:
/// reserves `96 kbps` + `4.0x` priority for Opus VoIP audio while scaling player face cams
/// `720p -> 360p -> 180p -> PAUSED`.
final class AdaptiveVideoController {
    static let audioReserveBps = 96_000
    static let degradeStreakRequired = 2
    static let recoveryStreakRequired = 5
    static let recoveryCooldownMs: Int64 = 8_000
    static let recoveryHeadroomBps = 120_000

    private var currentTier: VideoQualityTier
    private var audioOnlySaver = false
    private var degradedStreak = 0
    private var healthyStreak = 0
    private var lastDegradeMs: Int64 = 0
    private var lastReason = "Nominal"

    init(initialTier: VideoQualityTier = .hd720p) {
        self.currentTier = initialTier
    }

    @discardableResult
    func setAudioOnlySaver(_ enabled: Bool) -> AdaptiveVideoDecision {
        let wasEnabled = audioOnlySaver
        audioOnlySaver = enabled
        lastReason = enabled ? "Audio-Only Saver" : "Nominal"
        if !enabled && (wasEnabled || currentTier == .paused) {
            currentTier = .sd360p
        }
        degradedStreak = 0
        healthyStreak = 0
        return currentDecision()
    }

    func currentDecision() -> AdaptiveVideoDecision {
        if audioOnlySaver {
            return AdaptiveVideoDecision(
                tier: .paused,
                videoActive: false,
                audioPriorityMultiplier: 4.0,
                reason: "Audio-Only Saver"
            )
        }
        return AdaptiveVideoDecision(
            tier: currentTier,
            videoActive: currentTier != .paused,
            audioPriorityMultiplier: 4.0,
            reason: lastReason
        )
    }

    @discardableResult
    func evaluate(_ sample: NetworkQualitySample) -> AdaptiveVideoDecision {
        if audioOnlySaver {
            return currentDecision()
        }

        let severe = sample.availableOutgoingBitrateBps < 180_000 || sample.packetLossPercent >= 8.0
        if severe {
            healthyStreak = 0
            degradedStreak = 0
            let next: VideoQualityTier = (currentTier == .low180p || sample.availableOutgoingBitrateBps < 140_000)
                ? .paused
                : stepDown(currentTier)
            if next != currentTier {
                currentTier = next
                lastDegradeMs = sample.timestampMs
            }
            lastReason = String(
                format: "Severe congestion (%d kbps, %.1f%% loss)",
                sample.availableOutgoingBitrateBps / 1000,
                sample.packetLossPercent
            )
            return currentDecision()
        }

        let neededBps = currentTier.maxBitrateBps + Self.audioReserveBps
        let moderate = currentTier != .paused && (
            sample.availableOutgoingBitrateBps < neededBps ||
                sample.packetLossPercent >= 3.5 ||
                sample.rttMs >= 260
        )
        if moderate {
            healthyStreak = 0
            degradedStreak += 1
            if degradedStreak >= Self.degradeStreakRequired {
                let next = stepDown(currentTier)
                if next != currentTier {
                    currentTier = next
                    lastDegradeMs = sample.timestampMs
                }
                degradedStreak = 0
                lastReason = String(
                    format: "Audio-first step-down (%d kbps, %.1f%% loss)",
                    sample.availableOutgoingBitrateBps / 1000,
                    sample.packetLossPercent
                )
            }
            return currentDecision()
        }

        degradedStreak = 0
        if currentTier != .hd720p &&
            sample.packetLossPercent <= 1.0 &&
            sample.rttMs <= 160 &&
            (sample.timestampMs - lastDegradeMs) >= Self.recoveryCooldownMs {
            let candidate = stepUp(currentTier)
            let req = candidate.maxBitrateBps + Self.audioReserveBps + Self.recoveryHeadroomBps
            if sample.availableOutgoingBitrateBps >= req {
                healthyStreak += 1
                if healthyStreak >= Self.recoveryStreakRequired {
                    currentTier = candidate
                    healthyStreak = 0
                    lastReason = "Recovered (\(candidate.label))"
                }
            } else {
                healthyStreak = 0
            }
        } else {
            healthyStreak = 0
            if currentTier == .hd720p {
                lastReason = "Nominal"
            }
        }
        return currentDecision()
    }

    private func stepDown(_ tier: VideoQualityTier) -> VideoQualityTier {
        switch tier {
        case .hd720p: return .sd360p
        case .sd360p: return .low180p
        case .low180p, .paused: return .paused
        }
    }

    private func stepUp(_ tier: VideoQualityTier) -> VideoQualityTier {
        switch tier {
        case .paused: return .low180p
        case .low180p: return .sd360p
        case .sd360p, .hd720p: return .hd720p
        }
    }
}
