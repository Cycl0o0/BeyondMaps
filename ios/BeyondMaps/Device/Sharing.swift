import UIKit

/// Hands a text to the system's sheet of ways to send it.
@MainActor
func send(_ text: String) {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    guard let scene = scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first, var top = scene.keyWindow?.rootViewController else { return }
    while let next = top.presentedViewController { top = next }
    let sheet = UIActivityViewController(activityItems: [text], applicationActivities: nil)
    // On a large screen it stands in the middle of it, with no arrow.
    if let pop = sheet.popoverPresentationController {
        pop.sourceView = top.view
        pop.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
        pop.permittedArrowDirections = []
    }
    top.present(sheet, animated: true)
}
