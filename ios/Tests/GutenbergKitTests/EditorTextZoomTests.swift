import Foundation
import Testing

#if canImport(UIKit)
import UIKit
#endif

@testable import GutenbergKit

@Suite
struct EditorTextZoomTests {

    // MARK: - Unzoomed

    @Test("leaves the page unzoomed at the default text size")
    func defaultTextSize() {
        let zoom = EditorTextZoom(viewWidth: 375, textScale: 1)
        #expect(zoom.layoutWidth == nil)
        #expect(zoom.zoom == 1)
        #expect(zoom.viewportContent == EditorTextZoom.defaultViewport)
    }

    @Test("leaves the page unzoomed at smaller text sizes")
    func smallerTextSize() {
        let zoom = EditorTextZoom(viewWidth: 375, textScale: 0.82)
        #expect(zoom.layoutWidth == nil)
        #expect(zoom.viewportContent == EditorTextZoom.defaultViewport)
    }

    @Test("leaves the page unzoomed before the web view has a width")
    func zeroWidth() {
        let zoom = EditorTextZoom(viewWidth: 0, textScale: 1.35)
        #expect(zoom.layoutWidth == nil)
    }

    // MARK: - Zoomed

    @Test("narrows the layout to a whole pixel width that fills the view exactly")
    func exactFit() {
        let zoom = EditorTextZoom(viewWidth: 375, textScale: 1.35)
        let expectedZoom: CGFloat = 375 / 278
        #expect(zoom.layoutWidth == 278)
        #expect(zoom.zoom == expectedZoom)
        #expect(
            zoom.viewportContent
                == "width=278, initial-scale=\(expectedZoom), minimum-scale=\(expectedZoom), maximum-scale=\(expectedZoom), user-scalable=no"
        )
    }

    @Test("caps the zoom at the largest text sizes")
    func capped() {
        let capped = EditorTextZoom(viewWidth: 402, textScale: 3.1)
        let atCap = EditorTextZoom(viewWidth: 402, textScale: EditorTextZoom.maximumZoom)
        #expect(capped == atCap)
    }

    @Test(
        "fills the view without a sub-pixel gap",
        arguments: [320.0, 375, 390, 402, 440, 744, 834, 1024, 1210],
        [1.12, 1.24, 1.35]
    )
    func fillsView(viewWidth: CGFloat, textScale: CGFloat) throws {
        let zoom = EditorTextZoom(viewWidth: viewWidth, textScale: textScale)
        let layoutWidth = try #require(zoom.layoutWidth)
        #expect(abs(CGFloat(layoutWidth) * zoom.zoom - viewWidth) < 1e-9)
        #expect(zoom.zoom <= EditorTextZoom.maximumZoom + 0.01)
    }

    // MARK: - Script

    @Test("rewrites the page's viewport tag")
    func script() {
        let zoom = EditorTextZoom(viewWidth: 375, textScale: 1.35)
        #expect(
            zoom.script
                == "document.querySelector('meta[name=\"viewport\"]')?.setAttribute('content', '\(zoom.viewportContent)');"
        )
    }

    @Test("restores the viewport the editor's HTML declares")
    func defaultViewportMatchesHTML() throws {
        // `ios/Tests/GutenbergKitTests/` holds this file.
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 {
            root.deleteLastPathComponent()
        }
        let html = try String(contentsOf: root.appending(path: "src/index.html"), encoding: .utf8)
        #expect(html.contains("content=\"\(EditorTextZoom.defaultViewport)\""))
    }

    // MARK: - Text Scale

    #if canImport(UIKit)
    @Test("reads the default text size as no scaling")
    func defaultTextScale() {
        let traits = UITraitCollection(preferredContentSizeCategory: .large)
        #expect(EditorTextZoom.textScale(for: traits) == 1)
    }

    @Test("reads larger text sizes as scaling up")
    func largerTextScale() {
        let traits = UITraitCollection(preferredContentSizeCategory: .extraLarge)
        #expect(EditorTextZoom.textScale(for: traits) > 1)
    }
    #endif
}
