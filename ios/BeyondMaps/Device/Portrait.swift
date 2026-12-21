import Foundation
import UIKit

/// The picture the person chose for themselves, on the button to their own things. It is kept in the app's files: no
/// site is asked for it, and none is sent it.
final class Portrait {
    private let file: URL
    private let shown: MutableStateFlow<UIImage?>
    var picture: StateFlow<UIImage?> { shown }

    init(_ dir: URL) {
        file = dir.appendingPathComponent(Portrait.NAME)
        shown = MutableStateFlow((try? Data(contentsOf: file)).flatMap { UIImage(data: $0) })
    }

    /// Keeps the middle of a picture, small: it is drawn in a disc of a few dozen points. False when it cannot be read.
    func take(_ from: Data) async -> Bool {
        // The size as the picture is seen, turned the way the camera held it.
        guard let image = UIImage(data: from), image.size.width >= 1, image.size.height >= 1 else { return false }
        let width = Double(image.size.width * image.scale)
        let height = Double(image.size.height * image.scale)
        let scale = min(Double(Portrait.SIDE) / min(width, height), 1)
        let wide = max((width * scale).rounded(), 1)
        let high = max((height * scale).rounded(), 1)
        let side = min(wide, high)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let square = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            image.draw(in: CGRect(x: -(wide - side) / 2, y: -(high - side) / 2, width: wide, height: high))
        }
        guard let bytes = square.jpegData(compressionQuality: 0.9), (try? bytes.write(to: file, options: .atomic)) != nil else {
            try? FileManager.default.removeItem(at: file)
            return false
        }
        shown.value = square
        return true
    }

    func forget() {
        try? FileManager.default.removeItem(at: file)
        shown.value = nil
    }

    private static let NAME = "portrait.jpg"
    private static let SIDE = 384
}
