import AVFoundation
import Foundation

/// Says the instructions with the phone's own voice, lowering the music meanwhile.
final class Voice: NSObject, AVSpeechSynthesizerDelegate {
    private var engine: AVSpeechSynthesizer?

    func say(_ text: String, _ locale: Locale) {
        let tts = engine ?? {
            let made = AVSpeechSynthesizer()
            made.delegate = self
            made.usesApplicationAudioSession = true
            engine = made
            return made
        }()
        let utterance = AVSpeechUtterance(string: text)
        utterance.voice = AVSpeechSynthesisVoice(language: locale.identifier(.bcp47)) ?? AVSpeechSynthesisVoice(language: locale.language.languageCode?.identifier ?? "en") ?? AVSpeechSynthesisVoice(language: "en-US")
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .voicePrompt, options: [.duckOthers, .interruptSpokenAudioAndMixWithOthers])
        try? session.setActive(true)
        // A new instruction replaces the one being said: the old one is already behind.
        if tts.isSpeaking { tts.stopSpeaking(at: .immediate) }
        tts.speak(utterance)
    }

    private func release() {
        if engine?.isSpeaking != true { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) { release() }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) { release() }

    func quiet() {
        engine?.stopSpeaking(at: .immediate)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func end() {
        quiet()
        engine = nil
    }
}
