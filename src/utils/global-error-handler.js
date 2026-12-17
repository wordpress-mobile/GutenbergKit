import { logException } from './bridge';
import { debug } from './logger';

/**
 * Sets up global error handlers to catch and report unhandled errors
 * and promise rejections.
 */
export function setUpGlobalErrorHandlers() {
	// Catch unhandled errors
	window.addEventListener( 'error', ( event ) => {
		// "Script error." with no filename is the browser's sanitized form of a
		// cross-origin script error. There is no actionable information, so skip it.
		if ( event.message === 'Script error.' && ! event.filename ) {
			return;
		}

		if ( isResizeObserverLoopError( event ) ) {
			debug( `Ignored benign browser error: ${ event.message }` );
			return;
		}

		if ( isExternalError( event.filename, event.error ) ) {
			return;
		}

		const errorObj = event.error || new Error( event.message );

		logException( errorObj, {
			context: {
				filename: event.filename,
				lineno: event.lineno,
				colno: event.colno,
			},
			tags: {},
			isHandled: false,
			handledBy: 'window.error',
		} );
	} );

	// Catch unhandled promise rejections
	window.addEventListener( 'unhandledrejection', ( event ) => {
		// Convert rejection reason to Error if it isn't already
		const errorObj =
			event.reason instanceof Error
				? event.reason
				: new Error( String( event.reason ) );

		if ( isExternalError( undefined, errorObj ) ) {
			return;
		}

		logException( errorObj, {
			context: {},
			tags: {},
			isHandled: false,
			handledBy: 'unhandledrejection',
		} );
	} );
}

/**
 * Determines if an error is the browser's ResizeObserver loop notice.
 *
 * Browsers report this when a resize callback triggers further resizes in the
 * same frame; the pending notifications are delivered on the next frame, and
 * the event carries no error object or stack to act on. Requiring the missing
 * error object keeps thrown errors that merely mention the phrase reportable.
 *
 * @param {ErrorEvent} event - The error event
 * @return {boolean} True if the error is a ResizeObserver loop notice
 */
function isResizeObserverLoopError( event ) {
	return (
		! event.error &&
		( event.message?.includes( 'ResizeObserver loop' ) ?? false )
	);
}

/**
 * Determines if an error originated from an external third-party script.
 *
 * Detects external HTTP(S) URLs from different origins (third-party scripts).
 * GutenbergKit errors (same-origin, file://, or unknown sources) return false.
 *
 * @param {string|undefined} filename - The filename from the error event
 * @param {Error|undefined}  errorObj - The error object with stack trace
 * @return {boolean} True if the error is from an external source (should be filtered)
 */
function isExternalError( filename, errorObj ) {
	// Detect external HTTP(S) URLs from different origins (third-party scripts)
	if (
		filename?.startsWith( 'http' ) &&
		! filename.includes( window.location.origin )
	) {
		return true;
	}

	// Check stack trace for external URLs
	if ( errorObj?.stack ) {
		const stackLines = errorObj.stack.split( '\n' );
		for ( const line of stackLines ) {
			// Check if any line in stack contains external HTTP URL
			if (
				line.includes( 'http' ) &&
				! line.includes( window.location.origin )
			) {
				return true;
			}
		}
	}

	return false;
}
