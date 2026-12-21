import AVFoundation
import SwiftUI

// A browser linked to this phone: the browsers there are, the camera on the code one shows, what linking means before it
// is done, and the digits to carry over to the browser.

struct PairHead: View {
    let model: AppModel
    let p: PairPanel

    var body: some View {
        let title: Texts =
            switch p.step {
            case .Browsers: .pair_browser
            case .Scan: .pair_scan
            case .Confirm: .pair_confirm_title
            case .Digits: .pair_digits_title
            }
        TitleHead(string(title), nil) { model.back() }
    }
}

struct PairBody: View {
    let model: AppModel
    let p: PairPanel
    let padding: EdgeInsets
    @State private var undoing: Paired?

    var body: some View {
        let items = model.pairings.value
        let digits: String? = if case .Digits(let id) = p.step { id } else { nil }
        LazyColumn(padding) {
            switch p.step {
            case .Browsers:
                Browsers(items: items, said: p.said, onScan: { model.scanCode() }, onPaste: { model.pasteCode(p) }, onDigits: { model.showDigits($0) }, onUnlink: { undoing = $0 })
            case .Scan:
                Scan(said: p.said, onRead: { model.readCode(p, $0) }, onPaste: { model.pasteCode(p) })
            case .Confirm(let code):
                ConfirmPair(host: code.host, busy: p.busy, said: p.said) { model.link(p, code) }
            case .Digits(let id):
                let with = items.first { $0.id == id }
                PairDigits(digits: with?.check ?? "") { model.cancelPairing(p, with) }
            }
        }
        .task(id: digits) { if let digits { await model.awaitBrowser(p, digits) } }
        .alert(Text(verbatim: ""), isPresented: Binding(get: { undoing != nil }, set: { if !$0 { undoing = nil } }), presenting: undoing) { with in
            Button(string(.unlink), role: .destructive) {
                undoing = nil
                model.unpair(with)
            }
            Button(string(.cancel), role: .cancel) { undoing = nil }
        } message: { _ in
            Text(string(.pair_unlink_sure))
        }
    }
}

/// What there is to tell about the last thing tried.
private struct Said: View {
    let said: Texts?
    @Environment(\.tints) private var t

    var body: some View {
        if let said { Text(string(said)).style(Type.small).foregroundStyle(t.closed) }
    }
}

/// The browsers linked, those still waiting for their digits, and the ways to link one more.
struct Browsers: View {
    let items: [Paired]
    let said: Texts?
    let onScan: () -> Void
    let onPaste: () -> Void
    let onDigits: (Paired) -> Void
    let onUnlink: (Paired) -> Void
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if items.isEmpty { Text(string(.pair_none)).style(Type.body).padding(.horizontal, 18) }
            ForEach(items, id: \.id) { with in
                if let name = with.browser {
                    ListRow(name.isEmpty ? string(.pair_browser_unnamed) : name, under: { Under(with.host) }, lead: { IconDisc(Icons.Globe) }, trailing: {
                        Text(string(.unlink)).style(Type.label).foregroundStyle(t.tint).padding(.horizontal, 12).padding(.vertical, 15).tap(shape: Capsule()) { onUnlink(with) }
                    })
                } else {
                    ListRow(string(.pair_waiting), action: { onDigits(with) }, under: { Under(with.host) }, lead: { IconDisc(Icons.Globe, ground: t.fill, ink: t.soft) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
                }
            }
            VStack(alignment: .leading, spacing: 12) {
                Said(said: said)
                Wide(text: string(.pair_scan), onClick: onScan)
                WordButton(string(.pair_paste), icon: Icons.Copy, action: onPaste)
                Text(string(.pair_privacy)).style(Type.small).foregroundStyle(t.soft)
            }
            .padding(.horizontal, 18)
            .padding(.top, 14)
        }
    }
}

/// The camera on the code, once it may look. Before, why it asks; refused, the other way to give the code.
private struct Scan: View {
    let said: Texts?
    let onRead: (String) -> Void
    let onPaste: () -> Void
    @State private var allowed = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
    @State private var refused = false

    var body: some View {
        if !allowed || refused {
            CameraAsk(refused: refused, said: said, onAllow: {
                AVCaptureDevice.requestAccess(for: .video) { yes in
                    DispatchQueue.main.async {
                        allowed = yes
                        refused = !yes
                    }
                }
            }, onPaste: onPaste)
        } else {
            VStack(spacing: 12) {
                // The camera could not be opened: as when it may not be.
                CodeCamera(onRead: onRead) { refused = true }
                    .aspectRatio(1, contentMode: .fit)
                    .frame(maxWidth: 360)
                    .background(Color.black)
                    .clipShape(.group)
                Text(string(.pair_scan_hint)).style(Type.body).frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .leading, spacing: 12) {
                    Said(said: said)
                    WordButton(string(.pair_paste), icon: Icons.Copy, action: onPaste)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 18)
        }
    }
}

/// Why the camera is asked for; `refused`: it may not look, and the code can be pasted instead.
struct CameraAsk: View {
    let refused: Bool
    let said: Texts?
    let onAllow: () -> Void
    let onPaste: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(string(refused ? .pair_camera_refused : .pair_camera_why)).style(Type.body)
            if !refused { Wide(text: string(.pair_allow_camera), onClick: onAllow) }
            Said(said: said)
            WordButton(string(.pair_paste), icon: Icons.Copy, action: onPaste)
        }
        .padding(.horizontal, 18)
    }
}

/// What the camera sees, looked at for a code. `onRead` is told every code read, the same one more than once;
/// `onFailed`: no camera could be opened.
private struct CodeCamera: UIViewRepresentable {
    let onRead: (String) -> Void
    let onFailed: () -> Void

    func makeCoordinator() -> Lens { Lens() }

    func makeUIView(context: Context) -> Sight {
        let view = Sight()
        context.coordinator.read = onRead
        context.coordinator.failed = onFailed
        context.coordinator.start(view)
        return view
    }

    func updateUIView(_ view: Sight, context: Context) {
        context.coordinator.read = onRead
        context.coordinator.failed = onFailed
    }

    static func dismantleUIView(_ view: Sight, coordinator: Lens) { coordinator.stop() }

    /// Drawn as part of the screen, so that it takes the rounded corners and moves with the card.
    final class Sight: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }

        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    final class Lens: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
        private let session = AVCaptureSession()
        private let reader = DispatchQueue(label: "org.beyondmaps.code")
        private var light = [UInt8]()
        private var turning: AVCaptureDevice.RotationCoordinator?
        private var turned: NSKeyValueObservation?
        private var over = false
        var read: (String) -> Void = { _ in }
        var failed: () -> Void = {}

        func start(_ view: Sight) {
            let lens = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) ?? AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
            let pictures = AVCaptureVideoDataOutput()
            guard let lens, let input = try? AVCaptureDeviceInput(device: lens), session.canAddInput(input), session.canAddOutput(pictures) else {
                // No camera on this device, or none that can be opened now.
                DispatchQueue.main.async { [weak self] in
                    guard let self, !over else { return }
                    failed()
                }
                return
            }
            session.beginConfiguration()
            // Enough points for a code held at arm's length, and few enough to read several pictures a second.
            if session.canSetSessionPreset(.hd1280x720) { session.sessionPreset = .hd1280x720 }
            pictures.alwaysDiscardsLateVideoFrames = true
            pictures.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
            pictures.setSampleBufferDelegate(self, queue: reader)
            session.addInput(input)
            session.addOutput(pictures)
            session.commitConfiguration()
            view.preview.session = session
            view.preview.videoGravity = .resizeAspectFill
            let turning = AVCaptureDevice.RotationCoordinator(device: lens, previewLayer: view.preview)
            self.turning = turning
            Lens.turn(view.preview, turning.videoRotationAngleForHorizonLevelPreview)
            turned = turning.observe(\.videoRotationAngleForHorizonLevelPreview, options: .new) { [weak view] coordinator, _ in
                let angle = coordinator.videoRotationAngleForHorizonLevelPreview
                DispatchQueue.main.async {
                    if let view { Lens.turn(view.preview, angle) }
                }
            }
            let session = session
            reader.async { session.startRunning() }
        }

        private static func turn(_ preview: AVCaptureVideoPreviewLayer, _ angle: CGFloat) {
            if let connection = preview.connection, connection.isVideoRotationAngleSupported(angle) { connection.videoRotationAngle = angle }
        }

        func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
            guard let picture = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
            // Only the light of the picture is looked at, here and now: nothing of it is kept.
            CVPixelBufferLockBaseAddress(picture, .readOnly)
            let stride = CVPixelBufferGetBytesPerRowOfPlane(picture, 0)
            let width = CVPixelBufferGetWidthOfPlane(picture, 0)
            let height = CVPixelBufferGetHeightOfPlane(picture, 0)
            let count = stride * height
            guard let base = CVPixelBufferGetBaseAddressOfPlane(picture, 0) else {
                CVPixelBufferUnlockBaseAddress(picture, .readOnly)
                return
            }
            if light.count < count { light = [UInt8](repeating: 0, count: count) }
            light.withUnsafeMutableBytes { $0.copyMemory(from: UnsafeRawBufferPointer(start: base, count: count)) }
            CVPixelBufferUnlockBaseAddress(picture, .readOnly)
            guard let text = CodeReader.read(light, stride, width, height) else { return }
            DispatchQueue.main.async { [weak self] in
                guard let self, !over else { return }
                read(text)
            }
        }

        func stop() {
            over = true
            turned = nil
            turning = nil
            let session = session
            reader.async { session.stopRunning() }
        }
    }
}

/// Before anything is shared: the site the code is of, and what linking means.
struct ConfirmPair: View {
    let host: String
    let busy: Bool
    let said: Texts?
    let onLink: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        // A long address is cut where its parts are, so that it reads as it is.
        let address = host.replacingOccurrences(of: ".", with: ".\u{200B}")
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 13) {
                IconDisc(Icons.Globe)
                Text(address).style(Type.strong).lineLimit(3).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(t.fill, in: .group)
            Text(string(.pair_confirm, address)).style(Type.body)
            Said(said: said)
            Wide(text: string(.pair_link), busy: busy, onClick: onLink)
        }
        .padding(.horizontal, 18)
    }
}

/// The digits that only this phone and the browser of the code can work out, for the person to carry from one to the other.
struct PairDigits: View {
    let digits: String
    let onCancel: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        // Read out one by one, not as a number.
        let spelled = digits.map(String.init).joined(separator: " ")
        VStack(alignment: .leading, spacing: 14) {
            Text(digits).style(Type.huge.spaced(0.14)).lineLimit(1)
                .accessibilityLabel(spelled)
                .padding(.vertical, 28)
                .frame(maxWidth: .infinity)
                .background(t.fill, in: .group)
            Text(string(.pair_digits_about)).style(Type.body)
            Text(string(.pair_waiting)).style(Type.small).foregroundStyle(t.soft)
            WordButton(string(.cancel), action: onCancel)
        }
        .padding(.horizontal, 18)
    }
}
