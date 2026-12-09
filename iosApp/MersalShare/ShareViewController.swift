import SwiftUI
import UIKit

/// The extension's principal class: hosts ShareView and ends the request. Every way the sheet goes
/// away (Cancel, Close, done, swipe-down) goes through ShareModel.finish, which cancels the send and
/// closes the session before the request is completed or cancelled.
@objc(ShareViewController)
final class ShareViewController: UIViewController, UIAdaptivePresentationControllerDelegate {
    private let model = ShareModel()

    override func viewDidLoad() {
        super.viewDidLoad()
        model.onFinish = { [weak self] sent in self?.endRequest(sent: sent) }

        let host = UIHostingController(rootView: ShareView(model: model))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)

        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? [])
            .flatMap { $0.attachments ?? [] }
        model.start(providers: providers)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // Swipe-down on the sheet.
        (navigationController ?? self).presentationController?.delegate = self
    }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        model.finish(sent: model.phase == .done)
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        // Any other dismissal the delegate did not see.
        model.finish(sent: false)
    }

    private func endRequest(sent: Bool) {
        if sent {
            extensionContext?.completeRequest(returningItems: [], completionHandler: nil)
        } else {
            extensionContext?.cancelRequest(withError: NSError(domain: NSCocoaErrorDomain, code: NSUserCancelledError))
        }
    }
}
