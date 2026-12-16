import AgentProtocol
import AVFoundation
import Speech

enum VoiceRecording {
    static let targetSampleRate: Double = 16_000
    static let maxDurationSeconds: Double = 60 * 30

    static func pcm(_ url: URL) throws -> Data {
        let input = try AVAudioFile(forReading: url)
        let sourceFormat = input.processingFormat
        let sourceLength = input.length
        guard sourceLength > 0, sourceFormat.sampleRate > 0, sourceFormat.channelCount > 0 else {
            throw WireError.rejected("The voice note is empty. Record again.")
        }
        let duration = Double(sourceLength) / sourceFormat.sampleRate
        guard duration <= maxDurationSeconds else {
            throw WireError.rejected("Record a voice note up to 30 minutes long.")
        }

        // Fast path: already 16 kHz mono Int16.
        if abs(sourceFormat.sampleRate - targetSampleRate) < 1, sourceFormat.channelCount == 1 {
            let intFile = try AVAudioFile(forReading: url, commonFormat: .pcmFormatInt16, interleaved: false)
            var data = Data()
            data.reserveCapacity(Int(intFile.length) * 2)
            let chunkFrames: AVAudioFrameCount = 16_384
            guard let buffer = AVAudioPCMBuffer(pcmFormat: intFile.processingFormat, frameCapacity: chunkFrames) else {
                throw WireError.invalidResponse
            }
            while intFile.framePosition < intFile.length {
                buffer.frameLength = 0
                try intFile.read(into: buffer, frameCount: chunkFrames)
                guard buffer.frameLength > 0, let channel = buffer.int16ChannelData?[0] else { break }
                data.append(UnsafeBufferPointer(start: channel, count: Int(buffer.frameLength)))
            }
            guard !data.isEmpty else { throw WireError.rejected("Could not read the recorded audio.") }
            return data
        }

        // General path: resample any hardware/Bluetooth sample rate or channel count cleanly to 16 kHz mono Int16 PCM.
        guard let targetFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: targetSampleRate, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: sourceFormat, to: targetFormat) else {
            throw WireError.rejected("Could not prepare the voice note audio format.")
        }

        let inputChunk: AVAudioFrameCount = 8_192
        guard let inBuffer = AVAudioPCMBuffer(pcmFormat: sourceFormat, frameCapacity: inputChunk) else {
            throw WireError.invalidResponse
        }
        let ratio = targetSampleRate / sourceFormat.sampleRate
        let outputChunk = AVAudioFrameCount(max(4_096, ceil(Double(inputChunk) * ratio) + 1_024))
        guard let outBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: outputChunk) else {
            throw WireError.invalidResponse
        }

        var result = Data()
        result.reserveCapacity(Int(ceil(duration * targetSampleRate)) * 2)
        var reachedEOF = false

        while true {
            outBuffer.frameLength = 0
            var convError: NSError?
            let status = converter.convert(to: outBuffer, error: &convError) { _, outStatus in
                if reachedEOF {
                    outStatus.pointee = .endOfStream
                    return nil
                }
                inBuffer.frameLength = 0
                do {
                    try input.read(into: inBuffer, frameCount: inputChunk)
                    if inBuffer.frameLength == 0 {
                        reachedEOF = true
                        outStatus.pointee = .endOfStream
                        return nil
                    }
                    outStatus.pointee = .haveData
                    return inBuffer
                } catch {
                    reachedEOF = true
                    outStatus.pointee = .endOfStream
                    return nil
                }
            }
            if let convError { throw convError }
            if outBuffer.frameLength > 0, let samples = outBuffer.int16ChannelData?[0] {
                result.append(UnsafeBufferPointer(start: samples, count: Int(outBuffer.frameLength)))
            }
            if status == .endOfStream || status == .error { break }
            if reachedEOF && outBuffer.frameLength == 0 { break }
        }

        guard !result.isEmpty else { throw WireError.rejected("Could not convert the voice note audio.") }
        return result
    }
}

// As on Android, the phone caption is only a fallback. The node transcribes the complete take.
@MainActor
final class LocalCaption {
    private var recognition: SFSpeechRecognitionTask?
    private var text = ""
    private var finished = false
    private var file: URL?

    func begin(_ url: URL) {
        recognition?.cancel()
        file = url
        text = ""
        finished = false
        // Never pop an unexpected permission modal mid-send; only run local caption if already authorized.
        guard SFSpeechRecognizer.authorizationStatus() == .authorized,
              let recognizer = SFSpeechRecognizer(),
              recognizer.isAvailable,
              recognizer.supportsOnDeviceRecognition else {
            finished = true
            return
        }
        let request = SFSpeechURLRecognitionRequest(url: url)
        request.requiresOnDeviceRecognition = true
        recognition = recognizer.recognitionTask(with: request) { [weak self] result, error in
            Task { @MainActor in
                guard let self, self.file == url else { return }
                if let result { self.text = result.bestTranscription.formattedString }
                if error != nil || result?.isFinal == true { self.finished = true }
            }
        }
    }

    func fallback() async -> String {
        for _ in 0..<20 where !finished { try? await Task.sleep(for: .milliseconds(75)) }
        file = nil
        recognition?.cancel()
        recognition = nil
        finished = true
        return text
    }
}
