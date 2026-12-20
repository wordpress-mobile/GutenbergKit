import { useEffect } from '@wordpress/element';
import { computeCaretRect } from '@wordpress/dom';

/**
 * Scrolls the caret above the toolbar when the keyboard opens.
 *
 * WebKit scrolls the caret to the bottom edge of the web view, ignoring
 * `scroll-padding-bottom`, which leaves it behind the fixed toolbar.
 */
export function useCaretAboveToolbar() {
	useEffect( () => {
		let height = window.innerHeight;

		function onResize() {
			const { activeElement } = window.document;
			const isShorter = window.innerHeight < height;
			height = window.innerHeight;

			if ( ! isShorter || ! activeElement?.isContentEditable ) {
				return;
			}

			const { scrollPaddingBottom } = window.getComputedStyle(
				document.documentElement
			);
			// Round up: WebKit drops the fraction of a scroll position.
			const overlap = Math.ceil(
				computeCaretRect( window )?.bottom -
					( height - parseFloat( scrollPaddingBottom ) )
			);

			if ( overlap > 0 ) {
				// Not `scrollBy`, which WebKit adds to its own scroll.
				window.scrollTo( window.scrollX, window.scrollY + overlap );
			}
		}

		window.addEventListener( 'resize', onResize );
		return () => window.removeEventListener( 'resize', onResize );
	}, [] );
}
