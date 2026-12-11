import { __ } from '@wordpress/i18n';
import './style.scss';

/**
 * Displays an error notice when the editor fails to load.
 *
 * Simple error message avoids `@wordpress` components to avoid
 * complex dependency management during editor initialization.
 *
 * @param {Object} props       Component props
 * @param {string} props.error Error message displayed in the notice
 *
 * @return {Element} Editor load error component
 */
const EditorLoadError = ( { error } ) => {
	const errorMessage = error.message || error;
	let errorDetails = '';
	if ( errorMessage ) {
		errorDetails = `
			<details>
				<summary class="gutenberg-kit-editor-load-error__message">
					<i>
						${ escapeHTML( __( 'Tap to view error details', 'gutenberg-kit' ) ) }
					</i>
				</summary>
				<pre class="gutenberg-kit-editor-load-error__code">${ escapeHTML(
					errorMessage
				) }</pre>
			</details>`;
	}

	return `
		<div class="gutenberg-kit-editor-load-error">
			<div class="gutenberg-kit-editor-load-error__notice">
				<h1 class="gutenberg-kit-editor-load-error__heading">${ escapeHTML(
					__( 'Editor load error', 'gutenberg-kit' )
				) }</h1>
				<p class="gutenberg-kit-editor-load-error__message">
					${ escapeHTML(
						__(
							'Sorry, loading the editor failed. Please try again.',
							'gutenberg-kit'
						)
					) }
				</p>
				${ errorDetails }
			</div>
		</div>
	`;
};

/**
 * Escapes text for the notice's HTML, whose translations and error message come
 * from outside the editor.
 *
 * Not `@wordpress/escape-html`, which is read from `window.wp` and may not be
 * set up yet when loading fails.
 *
 * @param {string} text The text to escape.
 *
 * @return {string} The escaped text.
 */
function escapeHTML( text ) {
	return String( text )
		.replace( /&/g, '&amp;' )
		.replace( /</g, '&lt;' )
		.replace( />/g, '&gt;' );
}

export default EditorLoadError;
