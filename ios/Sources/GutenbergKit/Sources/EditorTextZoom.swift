import CoreGraphics
import Foundation

#if canImport(UIKit)
import UIKit
#endif

/// The page zoom that scales the editor with the system text size.
///
/// The web editor sizes its text in fixed pixels, so it ignores Dynamic Type.
/// Zooming the page scales text, icons and controls together, and narrowing the
/// layout width by the same factor makes the page re-wrap rather than overflow.
struct EditorTextZoom: Equatable {
    /// Caps the zoom so phone layouts stay usable; covers text sizes up to XXXL in full.
    static let maximumZoom: CGFloat = 1.35

    /// The viewport `src/index.html` declares, restored at the default text size.
    static let defaultViewport = "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no"

    /// The page's layout width in CSS pixels, or `nil` when the page isn't zoomed.
    let layoutWidth: Int?

    /// The page's scale, `1` when it isn't zoomed.
    let zoom: CGFloat

    /// - Parameters:
    ///   - viewWidth: The web view's width in points.
    ///   - textScale: The system text size relative to the default size.
    init(viewWidth: CGFloat, textScale: CGFloat) {
        let zoom = min(max(textScale, 1), Self.maximumZoom)
        guard zoom > 1, viewWidth > 0 else {
            self.layoutWidth = nil
            self.zoom = 1
            return
        }

        // Rounding the width to whole pixels, then deriving the zoom from it,
        // makes width × zoom equal the view width, so no sub-pixel gap shows at
        // the page's edge.
        let width = max((viewWidth / zoom).rounded(), 1)
        self.layoutWidth = Int(width)
        self.zoom = viewWidth / width
    }

    /// The `content` of the page's viewport tag. The scale is locked so the page
    /// can't be pinch-zoomed away from it.
    var viewportContent: String {
        guard let layoutWidth else {
            return Self.defaultViewport
        }
        return "width=\(layoutWidth), initial-scale=\(zoom), minimum-scale=\(zoom), maximum-scale=\(zoom), user-scalable=no"
    }

    /// Applies the zoom by rewriting the page's viewport tag.
    var script: String {
        "document.querySelector('meta[name=\"viewport\"]')?.setAttribute('content', '\(viewportContent)');"
    }
}

#if canImport(UIKit)
extension EditorTextZoom {
    /// The system text size relative to the default size, whose body text is 17 pt.
    static func textScale(for traitCollection: UITraitCollection) -> CGFloat {
        UIFontMetrics.default.scaledValue(for: 17, compatibleWith: traitCollection) / 17
    }
}
#endif
