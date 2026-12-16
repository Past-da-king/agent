import AgentProtocol
import AVFoundation
import Speech

enum VoiceRecording {
    static func pcm(_ url: URL) throws -> Data {
        let input = try AVAudioFile(forReading: url, commonFormat: .pcmFormatInt16, interleaved: false)
        guard input.processingFormat.sampleRate == 16000, input.processingFormat.channelCount == 1,
              input.length > 0, input.length <= 16000 * 60 * 30,
              let buffer = AVAudioPCMBuffer(pcmFormat: input.processingFormat, frameCapacity: AVAudioFrameCount(input.length))
        else { throw WireError.rejected("Record a voice note up to 30 minutes long.") }
        try input.read(into: buffer)
        guard let samples = buffer.int16ChannelData, Int64(buffer.frameLength) == input.length else { throw WireError.invalidResponse }
        return Data(bytes: samples[0], count: Int(buffer.frameLength) * 2)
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
        guard let recognizer = SFSpeechRecognizer(), recognizer.supportsOnDeviceRecognition else { finished = true; return }
        SFSpeechRecognizer.requestAuthorization { status in
            Task { @MainActor in
                guard self.file == url else { return }
                guard status == .authorized else { self.finished = true; return }
                let request = SFSpeechURLRecognitionRequest(url: url)
                request.requiresOnDeviceRecognition = true
                self.recognition = recognizer.recognitionTask(with: request) { result, error in
                    Task { @MainActor in
                        guard self.file == url else { return }
                        if let result { self.text = result.bestTranscription.formattedString }
                        if error != nil || result?.isFinal == true { self.finished = true }
                    }
                }
            }
        }
    }

    func fallback() async -> String {
        for _ in 0..<30 where !finished { try? await Task.sleep(for: .milliseconds(100)) }
        file = nil
        recognition?.cancel()
        recognition = nil
        finished = true
        return text
    }
}
