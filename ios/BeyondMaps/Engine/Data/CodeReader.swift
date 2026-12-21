import CoreGraphics
import Foundation
import Vision

/// Finds the code in a picture and reads it. The picture is its light alone, a byte a point, as a camera hands it over.
enum CodeReader {
    /// `stride`: how many bytes a row takes in `light`, which can be more than the `width` of the picture. The code may
    /// lie any way round, dark on light. Nil when none can be read.
    static func read(_ light: [UInt8], _ stride: Int, _ width: Int, _ height: Int) -> String? {
        if width <= 0 || height <= 0 || stride < width || light.count < (height - 1) * stride + width { return nil }
        guard let provider = CGDataProvider(data: Data(light) as CFData),
              let picture = CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: stride, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent) else { return nil }
        return read(picture)
    }

    static func read(_ picture: CGImage) -> String? {
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        try? VNImageRequestHandler(cgImage: picture).perform([request])
        return request.results?.compactMap(\.payloadStringValue).first
    }
}
