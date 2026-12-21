import Foundation
import MapboxCommon

/// The tiles the renderer fetches from the other services count in their allowances too.
final class TileCounter: NSObject, HttpServiceInterceptorInterface {
    /// The renderer's own: it is given the counter, not kept by it.
    private static var shared: TileCounter?

    static func begin(_ quota: Quota) {
        let counter = TileCounter(quota)
        shared = counter
        HttpServiceFactory.setHttpServiceInterceptorForInterceptor(counter)
    }

    private let quota: Quota

    private init(_ quota: Quota) {
        self.quota = quota
    }

    func onRequest(for request: HttpRequest, continuation: @escaping HttpServiceInterceptorRequestContinuation) {
        let url = request.url
        let product: Product? =
            if url.contains("vector.hereapi.com") || url.contains("maps.hereapi.com") { .HereTiles }
            else if url.contains("api.tomtom.com") { url.contains("/traffic/") ? .TomTomTraffic : url.contains("/tile/") ? .TomTomTiles : nil }
            else if url.contains("arcgis.com") && url.contains("/tile/") { .EsriTiles }
            else { nil }
        do {
            if let product { try quota.spend(product) }
            continuation(HttpRequestOrResponse.fromHttpRequest(request))
        } catch {
            // Sent nowhere: the map keeps what it has.
            let refused = HttpResponse(identifier: 0, request: request, result: .failure(HttpRequestError(type: .otherError, message: "allowance")))
            continuation(HttpRequestOrResponse.fromHttpResponse(refused))
        }
    }

    func onResponse(for response: HttpResponse, continuation: @escaping HttpServiceInterceptorResponseContinuation) {
        continuation(response)
    }
}
