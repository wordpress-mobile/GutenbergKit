import { logException } from './bridge';
import { debug } from './logger';

const MAX_REASON_MESSAGE_LENGTH = 200;
const MAX_REASON_KEYS = 10;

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
		const { error: errorObj, context } = normalizeRejection( event.reason );

		// Only a thrown Error's stack can point at an external script; errors
		// built here hold our own frames, plus a message line that V8 includes
		// and that a code like `http_request_failed` would falsely match.
		if (
			event.reason instanceof Error &&
			isExternalError( undefined, errorObj )
		) {
			return;
		}

		logException( errorObj, {
			context,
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

/**
 * Converts a promise rejection reason into an error to report and its context.
 *
 * Objects, such as API fetch failures (`{ code, message, data }`) or fetch
 * `Response`s, would otherwise be reported as "[object Object]" or similar.
 * Their code, or else their type, titles the report; the message stays in the
 * context so titles read the same in every locale. Context values are flat
 * strings because the Android host reads each with Gson's `asString`, which
 * throws on nested objects.
 *
 * @param {unknown} reason - The rejection reason
 * @return {{error: Error, context: Object<string, string>}} The error to report and its context
 */
function normalizeRejection( reason ) {
	if ( reason instanceof Error ) {
		return { error: reason, context: {} };
	}

	if ( typeof reason !== 'object' || reason === null ) {
		return { error: new Error( String( reason ) ), context: {} };
	}

	// The built-in type tag survives minification, unlike constructor names.
	const type = Object.prototype.toString.call( reason ).slice( 8, -1 );
	const hasCode = typeof reason.code === 'string' && reason.code !== '';
	const title = hasCode ? reason.code : `${ type } without code`;
	const error = new Error( `Unhandled rejection: ${ title }` );
	const context = { reasonType: type, reasonKeys: describeKeys( reason ) };

	if ( hasCode ) {
		context.reasonCode = reason.code;
	}

	if ( typeof reason.message === 'string' ) {
		context.reasonMessage = reason.message.slice(
			0,
			MAX_REASON_MESSAGE_LENGTH
		);
	}

	// API fetch errors nest the status in `data`; a `Response` carries its own.
	const status = reason.data?.status ?? reason.status;
	if ( typeof status === 'number' || typeof status === 'string' ) {
		context.reasonStatus = String( status );
	}

	return { error, context };
}

/**
 * Lists an object's own keys, sorted and capped, to hint at its source.
 *
 * @param {Object} object - The object to describe
 * @return {string} The comma-separated keys, noting any beyond the cap
 */
function describeKeys( object ) {
	const keys = Object.keys( object ).sort();
	const listed = keys.slice( 0, MAX_REASON_KEYS );

	if ( keys.length > MAX_REASON_KEYS ) {
		listed.push( `+${ keys.length - MAX_REASON_KEYS } more` );
	}

	return listed.join( ', ' );
}
