import AVFoundation
import Speech

/// What is said to the app, as text: the phone's own recognition, on the phone itself when it can, until the person stops
/// talking.
@MainActor
@Observable
final class Listener {
    enum Hearing {
        case On
        /// No recognition for this language on this phone.
        case Unavailable
        /// Refused before: the system no longer asks, only its page for the app can allow it.
        case RefusedBefore
        case Refused
    }

    /// The words heard so far.
    private(set) var heard = ""
    private(set) var on = false

    @ObservationIgnored private let engine = AVAudioEngine()
    @ObservationIgnored private var request: SFSpeechAudioBufferRecognitionRequest?
    @ObservationIgnored private var task: SFSpeechRecognitionTask?
    @ObservationIgnored private var quiet: Task<Void, Never>?
    @ObservationIgnored private var done: (@MainActor (String?) -> Void)?

    /// Listens; `done` gets what was said once the person stops, nil when nothing was.
    func listen(_ done: @escaping @MainActor (String?) -> Void) async -> Hearing {
        stop()
        guard let recognizer = SFSpeechRecognizer() ?? SFSpeechRecognizer(locale: Locale(identifier: language())), recognizer.isAvailable else { return .Unavailable }
        if SFSpeechRecognizer.authorizationStatus() == .denied || AVAudioApplication.shared.recordPermission == .denied { return .RefusedBefore }
        let speech = await withCheckedContinuation { going in SFSpeechRecognizer.requestAuthorization { going.resume(returning: $0 == .authorized) } }
        guard speech, await AVAudioApplication.requestRecordPermission() else { return .Refused }
        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        if recognizer.supportsOnDeviceRecognition { request.requiresOnDeviceRecognition = true }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)
            let input = engine.inputNode
            input.installTap(onBus: 0, bufferSize: 1_024, format: input.outputFormat(forBus: 0)) { buffer, _ in request.append(buffer) }
            engine.prepare()
            try engine.start()
        } catch {
            stop()
            return .Unavailable
        }
        self.request = request
        self.done = done
        on = true
        task = recognizer.recognitionTask(with: request) { [weak self] result, error in
            let words = result?.bestTranscription.formattedString
            let final = result?.isFinal == true || error != nil
            Task { @MainActor in self?.heard(words, final) }
        }
        // Nothing said at all.
        wait(6)
        return .On
    }

    /// Stops listening: what was heard is what was said.
    func finish() {
        let said = heard.trimmingCharacters(in: .whitespacesAndNewlines)
        let done = done
        stop()
        done?(said.isEmpty ? nil : said)
    }

    /// Stops listening, and forgets what was heard.
    func stop() {
        quiet?.cancel()
        quiet = nil
        if engine.isRunning {
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
        }
        request?.endAudio()
        request = nil
        task?.cancel()
        task = nil
        done = nil
        if on { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        on = false
        heard = ""
    }

    private func heard(_ words: String?, _ final: Bool) {
        guard on else { return }
        if let words { heard = words }
        if final { return finish() }
        // The person stopped talking.
        if words != nil { wait(1.6) }
    }

    private func wait(_ seconds: Double) {
        quiet?.cancel()
        quiet = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            if !Task.isCancelled { self?.finish() }
        }
    }
}
