import Foundation
import ImageIO
import UIKit

/// Photos of places, from the sites that publish them. Held in memory only; nothing is sent but the request.
final class ImageLoader: NSObject, URLSessionTaskDelegate {
    private lazy var client: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 6
        c.timeoutIntervalForResource = 15
        c.urlCache = nil
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()
    private let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.totalCostLimit = 48 * 1024 * 1024
        return c
    }()

    func cached(_ url: String) -> UIImage? { cache.object(forKey: url as NSString) }

    func load(_ url: String, _ targetPx: Int) async -> UIImage? {
        if let image = cached(url) { return image }
        guard let address = URL(string: url), address.scheme == "https" || address.scheme == "http" else { return nil }
        var request = URLRequest(url: address)
        request.setValue("Mozilla/5.0 (iPhone)", forHTTPHeaderField: "User-Agent")
        request.setValue("image/*", forHTTPHeaderField: "Accept")
        guard let (bytes, response) = try? await client.data(for: request), let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode), bytes.count <= ImageLoader.MAX,
              let source = CGImageSourceCreateWithData(bytes as CFData, nil),
              let bounds = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = bounds[kCGImagePropertyPixelWidth] as? Int, let height = bounds[kCGImagePropertyPixelHeight] as? Int else { return nil }
        // Icons and tracking pixels are not photos.
        if width < 200 || height < 150 { return nil }
        let side = max(width, height) * max(targetPx, 1) / max(min(width, height), 1)
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: min(side, max(width, height))]
        guard let picture = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        let image = UIImage(cgImage: picture)
        cache.setObject(image, forKey: url as NSString, cost: picture.bytesPerRow * picture.height)
        return image
    }

    /// A page that moves from https to http is not followed.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest) async -> URLRequest? {
        request.url?.scheme == task.originalRequest?.url?.scheme ? request : nil
    }

    private static let MAX = 10 * 1024 * 1024
}
