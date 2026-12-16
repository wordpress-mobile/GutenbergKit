# Dependency patches

Sometimes there are problems with dependencies that can be solved by patching them. Gutenberg uses [patch-package](https://www.npmjs.com/package/patch-package) to patch npm dependencies when they're installed.

Existing patches should be described and justified here.

Installs fail when a patch no longer applies, locally and on CI. A patch that applies to a newer version than its filename names only logs a version-mismatch warning, so dependency updates can merge without touching the patch. Regenerate the patch with `npx patch-package <package-name>` when you next change it, or to clear the warning.

`e2e/dependency-patches.spec.js` tests the behavior each patch provides, since a patch can apply cleanly to a new version yet stop having an effect. Add a test there with each new patch, unless an existing test or the build already fails without it.

## Patches

### `@wordpress/block-editor`

-   Expose an `open` prop on the `Inserter` component, allowing toggling the inserter visibility via the quick inserter's "Browse all" button.
-   Disable `stripExperimentalSettings` in the `BlockEditorProvider` component so that the Patterns and Media inserter tabs function.
-   Allow setting popover props for the `Inserter` component, so we can improve the mobile screen reader experience by marking it as a modal dialog.
-   Prevent the insertion point popover from appearing on touch devices in `InserterListItem`. The popover (triggered by `onMouseEnter`) disrupts tap/click events, requiring users to tap inserter items twice before they are inserted.
-   Shift the `BlockSwitcher`, `BlockStylesDropdown` and `BlockSettingsDropdown` popovers to keep them on screen. Each opens at an edge of its button in the editor's bottom toolbar and otherwise runs off narrow layouts, such as phones or the iOS editor zoomed for larger text sizes. The toolbar can't always scroll them back into view: e.g., an Accordion Item's toolbar is too short to scroll.
-   Add `./build-module/components/inserter/media-tab/*` and `./build-module/components/inserter/hooks/*` to the package's `exports` field to allow importing internal inserter modules used by the native inserter component. Note: Creating this patch required using `--exclude='^$'` due to a [patch-package limitation](https://github.com/ds300/patch-package/issues/250).

### `@wordpress/env`

-   Remove the `--login` CLI flag and Blueprint `login` step from the Playground runtime. Playground's auto-login behavior causes 302 redirects on every first request and interferes with application password authentication by injecting WordPress session cookies that conflict with the `Authorization` header ([wordpress-playground#1611](https://github.com/WordPress/wordpress-playground/issues/1611)). Without this patch, all REST API requests via Basic Auth (application passwords) fail with `rest_not_logged_in`. WordPress admin login remains available via `wp-login.php` with the default `admin`/`password` credentials.
-   Use the `rewrite-wp-config` method for the Blueprint `defineWpConfigConsts` step instead of the default `define-before-run`. The default method defines PHP constants only during Blueprint execution and does not persist them to `wp-config.php`, so subsequent HTTP requests (e.g., REST API calls for credential provisioning) do not see them. This causes WordPress to disable application passwords on non-HTTPS sites because `WP_ENVIRONMENT_TYPE` is not set to `local`.

### `@wordpress/block-library`

-   Enable image resizing on mobile devices by removing the `isLargeViewport` check from the `isResizable` condition in the `Image` component. The resizing feature appears to work well enough now, in contrast to the description in https://github.com/WordPress/gutenberg/issues/2675.
-   Remove the private `editableRoot` opt-in from the `Paragraph`, `List Item`, and `Heading` blocks ([gutenberg#81542](https://github.com/WordPress/gutenberg/pull/81542), [gutenberg#82816](https://github.com/WordPress/gutenberg/pull/82816), [gutenberg#84358](https://github.com/WordPress/gutenberg/pull/84358)). Selecting any of these blocks makes the writing flow wrapper an editing host that takes focus, which breaks iOS caret placement: taps fail to move or show the caret (especially into the post title), typing doesn't reach the selected block, and the caret scrolls beneath the block toolbar. Remove this once upstream fixes iOS editing under the editable root (e.g., [gutenberg#84857](https://github.com/WordPress/gutenberg/pull/84857)) and it is verified in GutenbergKit.

### `@wordpress/editor`

-   Add `./build-style/*` to the package's `exports` field to allow importing CSS files. The package added an `exports` field in [this commit](https://github.com/WordPress/gutenberg/commit/f13dcfaa60) that restricts importable paths, but omitted CSS assets. Note: Creating this patch required using `--exclude='^$'` due to a [patch-package limitation](https://github.com/ds300/patch-package/issues/250).

### `@wordpress/format-library`

-   Add `./build-style/*` to the package's `exports` field to allow importing CSS files. The package added an `exports` field in [this commit](https://github.com/WordPress/gutenberg/commit/f13dcfaa60) that restricts importable paths, but omitted CSS assets. Note: Creating this patch required using `--exclude='^$'` due to a [patch-package limitation](https://github.com/ds300/patch-package/issues/250).

### `mousetrap`

-   Fix the `global-bind` plugin failing under Vite 8's Rolldown bundler due to import reordering. Rolldown may execute the `global-bind` side-effect import before the main `mousetrap` module ([rolldown#6436](https://github.com/rolldown/rolldown/issues/6436), [vite#5142](https://github.com/vitejs/vite/issues/5142)), so `window.Mousetrap` is not yet set when the plugin's IIFE checks `typeof Mousetrap`. The patch adds a `require("mousetrap")` fallback so the plugin resolves Mousetrap via the module system instead of relying on the global. We opted for a targeted patch over Rolldown's `output.strictExecutionOrder` option to avoid the bundle size increase that option incurs.
