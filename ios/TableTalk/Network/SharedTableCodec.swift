import Foundation

/// Binary Shared Table audio codec matching TableTalk Android & tabletone.ai.studio WebSocket framing:
/// - Magic 0xA1 (161): 8-byte little-endian header + 16-bit LE PCM
/// - Magic 0xA2 (162): 12-byte little-endian header + 4-bit IMA-ADPCM
enum SharedTableCodec {
    static let magicPcm16: UInt8 = 0xA1
    static let magicAdpcm4: UInt8 = 0xA2
    static let magicMultiSender: UInt8 = 0xA3

    private static let imaIndexTable: [Int] = [
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8,
    ]

    private static let imaStepTable: [Int] = [
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    ]

    struct DecodedPacket {
        let samples: [Float]
        let sampleRate: Int
        let sequence: Int
        let lowLatencyFlag: Bool
        let senderSlot: Int
    }

    final class EncoderState {
        var predictor: Int = 0
        var stepIndex: Int = 0
        var sequence: Int = 0
    }

    static func encodeFrame(
        codec: StreamCodec,
        samples: [Float],
        frameCount: Int,
        sampleRate: Int,
        state: EncoderState,
        lowLatencyFlag: Bool
    ) -> Data {
        switch codec {
        case .pcm16Bit:
            let seq = state.sequence
            state.sequence = (seq + 1) & 0xFFFF
            return encodePcm16(
                samples: samples,
                frameCount: frameCount,
                sampleRate: sampleRate,
                sequence: seq,
                lowLatencyFlag: lowLatencyFlag
            )
        default:
            return encodeAdpcm4(
                samples: samples,
                frameCount: frameCount,
                sampleRate: sampleRate,
                state: state,
                lowLatencyFlag: lowLatencyFlag
            )
        }
    }

    static func encodePcm16(
        samples: [Float],
        frameCount: Int,
        sampleRate: Int,
        sequence: Int,
        lowLatencyFlag: Bool
    ) -> Data {
        var data = Data(capacity: 8 + frameCount * 2)
        data.append(magicPcm16)
        data.append(lowLatencyFlag ? 1 : 0)
        appendUInt16LE(UInt16(sequence & 0xFFFF), to: &data)
        appendInt32LE(Int32(sampleRate), to: &data)

        for i in 0..<frameCount {
            let clamped = max(-1.0 as Float, min(1.0 as Float, samples[i]))
            let scaled = Int((clamped * 32767.0).rounded())
            let s16 = Int16(max(-32768, min(32767, scaled)))
            appendInt16LE(s16, to: &data)
        }
        return data
    }

    static func encodeAdpcm4(
        samples: [Float],
        frameCount: Int,
        sampleRate: Int,
        state: EncoderState,
        lowLatencyFlag: Bool
    ) -> Data {
        let payloadBytes = (frameCount + 1) / 2
        var data = Data(capacity: 12 + payloadBytes)
        let flags = UInt8((lowLatencyFlag ? 1 : 0) | ((state.stepIndex & 0x7F) << 1))
        let seq = state.sequence
        state.sequence = (seq + 1) & 0xFFFF

        data.append(magicAdpcm4)
        data.append(flags)
        appendUInt16LE(UInt16(seq & 0xFFFF), to: &data)
        appendInt32LE(Int32(sampleRate), to: &data)
        appendInt16LE(Int16(max(-32768, min(32767, state.predictor))), to: &data)
        appendUInt16LE(UInt16(max(0, min(65535, frameCount))), to: &data)

        var pred = state.predictor
        var stepIdx = max(0, min(88, state.stepIndex))
        var packed: UInt8 = 0

        for i in 0..<frameCount {
            let clamped = max(-1.0 as Float, min(1.0 as Float, samples[i]))
            let target = max(-32768, min(32767, Int((clamped * 32767.0).rounded())))
            let step = imaStepTable[stepIdx]
            var diff = target - pred
            var nibble = 0
            if diff < 0 {
                nibble = 8
                diff = -diff
            }
            var delta = step >> 3
            if diff >= step {
                nibble |= 4
                diff -= step
                delta += step
            }
            if diff >= (step >> 1) {
                nibble |= 2
                diff -= (step >> 1)
                delta += (step >> 1)
            }
            if diff >= (step >> 2) {
                nibble |= 1
                delta += (step >> 2)
            }

            pred = (nibble & 8) != 0 ? (pred - delta) : (pred + delta)
            pred = max(-32768, min(32767, pred))
            stepIdx = max(0, min(88, stepIdx + imaIndexTable[nibble]))

            if (i & 1) == 0 {
                packed = UInt8(nibble & 0x0F)
            } else {
                packed |= UInt8((nibble & 0x0F) << 4)
                data.append(packed)
            }
        }
        if (frameCount & 1) == 1 {
            data.append(packed)
        }

        state.predictor = pred
        state.stepIndex = stepIdx
        return data
    }

    static func decode(_ data: Data) -> DecodedPacket? {
        return decodeSlice(data, offset: 0, senderSlot: 0)
    }

    private static func decodeSlice(_ data: Data, offset: Int, senderSlot: Int) -> DecodedPacket? {
        guard data.count - offset >= 8 else { return nil }
        let magic = data[offset]

        if magic == magicMultiSender {
            guard data.count - offset >= 10 else { return nil }
            let slot = Int(data[offset + 1] & 0x07)
            return decodeSlice(data, offset: offset + 2, senderSlot: slot)
        } else if magic == magicPcm16 {
            let flags = Int(data[offset + 1])
            let seq = Int(readUInt16LE(data, offset: offset + 2))
            let rawRate = Int(readInt32LE(data, offset: offset + 4))
            let sampleRate = max(8000, min(96000, rawRate))
            let count = (data.count - offset - 8) / 2
            var out = [Float](repeating: 0, count: count)
            for i in 0..<count {
                let s = readInt16LE(data, offset: offset + 8 + i * 2)
                out[i] = Float(s) / 32768.0
            }
            return DecodedPacket(
                samples: out,
                sampleRate: sampleRate,
                sequence: seq,
                lowLatencyFlag: (flags & 1) != 0,
                senderSlot: senderSlot
            )
        } else if magic == magicAdpcm4 {
            guard data.count - offset >= 12 else { return nil }
            let flags = Int(data[offset + 1])
            let seq = Int(readUInt16LE(data, offset: offset + 2))
            let rawRate = Int(readInt32LE(data, offset: offset + 4))
            let sampleRate = max(8000, min(96000, rawRate))
            var pred = Int(readInt16LE(data, offset: offset + 8))
            let sampleCount = Int(readUInt16LE(data, offset: offset + 10))
            var stepIdx = max(0, min(88, (flags >> 1) & 0x7F))

            let maxAvailable = (data.count - offset - 12) * 2
            let count = min(sampleCount, maxAvailable)
            var out = [Float](repeating: 0, count: count)
            var byteIndex = offset + 12
            var currentByte = 0

            for i in 0..<count {
                let nibble: Int
                if (i & 1) == 0 {
                    currentByte = Int(data[byteIndex])
                    byteIndex += 1
                    nibble = currentByte & 0x0F
                } else {
                    nibble = (currentByte >> 4) & 0x0F
                }
                let step = imaStepTable[stepIdx]
                var delta = step >> 3
                if (nibble & 4) != 0 { delta += step }
                if (nibble & 2) != 0 { delta += (step >> 1) }
                if (nibble & 1) != 0 { delta += (step >> 2) }
                pred = (nibble & 8) != 0 ? (pred - delta) : (pred + delta)
                pred = max(-32768, min(32767, pred))
                stepIdx = max(0, min(88, stepIdx + imaIndexTable[nibble]))
                out[i] = Float(pred) / 32768.0
            }

            return DecodedPacket(
                samples: out,
                sampleRate: sampleRate,
                sequence: seq,
                lowLatencyFlag: (flags & 1) != 0,
                senderSlot: senderSlot
            )
        }
        return nil
    }

    private static func appendUInt16LE(_ v: UInt16, to data: inout Data) {
        var le = v.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private static func appendInt16LE(_ v: Int16, to data: inout Data) {
        var le = v.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private static func appendInt32LE(_ v: Int32, to data: inout Data) {
        var le = v.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private static func readUInt16LE(_ data: Data, offset: Int) -> UInt16 {
        UInt16(data[offset]) | (UInt16(data[offset + 1]) << 8)
    }

    private static func readInt16LE(_ data: Data, offset: Int) -> Int16 {
        Int16(bitPattern: readUInt16LE(data, offset: offset))
    }

    private static func readInt32LE(_ data: Data, offset: Int) -> Int32 {
        let b0 = UInt32(data[offset])
        let b1 = UInt32(data[offset + 1]) << 8
        let b2 = UInt32(data[offset + 2]) << 16
        let b3 = UInt32(data[offset + 3]) << 24
        return Int32(bitPattern: b0 | b1 | b2 | b3)
    }
}

final class RemoteJitterBuffer {
    private let lock = NSLock()
    private let capacity: Int
    private var ring: [Float]
    private var writePos = 0
    private var readPos = 0
    private var bufferedCount = 0

    init(capacity: Int = 48000) {
        self.capacity = capacity
        self.ring = [Float](repeating: 0, count: capacity)
    }

    func clear() {
        lock.lock()
        writePos = 0
        readPos = 0
        bufferedCount = 0
        lock.unlock()
    }

    func pushPacket(samples: [Float], sourceRate: Int, targetRate: Int, targetJitterMs: Float = 8.0) {
        guard !samples.isEmpty else { return }
        let ratio = (sourceRate == targetRate || sourceRate <= 0)
            ? 1.0
            : Double(sourceRate) / Double(targetRate)
        let outCount = ratio == 1.0 ? samples.count : max(1, Int(Double(samples.count) / ratio))

        lock.lock()
        defer { lock.unlock() }

        let maxBacklog = max(512, Int(Float(targetRate) * 0.10))
        let trimTarget = max(256, Int(Float(targetRate) * (targetJitterMs / 1000.0)))
        if bufferedCount + outCount > maxBacklog {
            let keep = min(bufferedCount, trimTarget)
            let drop = bufferedCount - keep
            readPos = (readPos + drop) % capacity
            bufferedCount = keep
        }

        for i in 0..<outCount {
            let sample: Float
            if ratio == 1.0 {
                sample = samples[i]
            } else {
                let pos = Double(i) * ratio
                let idx = min(samples.count - 1, Int(pos))
                let nextIdx = min(samples.count - 1, idx + 1)
                let frac = Float(pos - Double(idx))
                sample = samples[idx] + frac * (samples[nextIdx] - samples[idx])
            }
            ring[writePos] = sample
            writePos = (writePos + 1) % capacity
            if bufferedCount < capacity {
                bufferedCount += 1
            } else {
                readPos = (readPos + 1) % capacity
            }
        }
    }

    func drain(into destination: inout [Float], maxFrames: Int) -> Int {
        lock.lock()
        defer { lock.unlock() }
        let count = min(maxFrames, bufferedCount)
        for i in 0..<count {
            destination[i] = ring[readPos]
            readPos = (readPos + 1) % capacity
        }
        bufferedCount -= count
        return count
    }
}
