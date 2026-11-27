/**
 * Reports what the editor does with the post it's editing to the native host:
 * each request for the post when it's sent and when it completes.
 *
 * Stand-in for the editor protocol until GutenbergKit builds it. The host
 * opts in with `GBKit.reportsPostActivity`; without it, nothing is reported.
 * Reports never wait for the host: the request goes ahead whatever the host
 * does with them.
 */

import {
	getGBKit,
	getPostPath,
	getPostReference,
	onPostRequestSent,
	onPostRequestCompleted,
	onPostRequestFailed,
} from './bridge';

let requestCount = 0;

/**
 * Whether the host asked for the post's activity to be reported. With it, the
 * editor also saves the post itself.
 *
 * @return {boolean} True when the host opted in.
 */
export function reportsPostActivity() {
	return getGBKit().reportsPostActivity === true;
}

/**
 * Whether a request is for the post being edited: its path, the paths below
 * it, or, for a post that isn't on the server yet, a create in its
 * collection.
 *
 * @param {Object} options The `apiFetch` options.
 * @return {boolean} True for the post's requests.
 */
export function isPostActivityRequest( options ) {
	const { post } = getGBKit();
	if ( typeof options.path !== 'string' || ! post ) {
		return false;
	}

	const reference = getPostReference( post );
	const postPath = getPostPath( reference );
	const pathname = options.path.split( '?' )[ 0 ];
	const method = ( options.method ?? 'GET' ).toUpperCase();
	const collectionPath = `/${ reference.restNamespace }/${ reference.restBase }`;

	return (
		pathname === postPath ||
		pathname.startsWith( `${ postPath }/` ) ||
		( reference.id === -1 &&
			method === 'POST' &&
			pathname === collectionPath )
	);
}

/**
 * `apiFetch` middleware that reports each request for the post, and its
 * response or failure, then hands Gutenberg the same result it would have got
 * without it.
 *
 * @param {Object}                                 options The `apiFetch` options.
 * @param {(options: Object) => Promise<Response>} next    The next middleware.
 * @return {Promise<Object|Response|null>} What `apiFetch` would have returned.
 */
export async function postActivityMiddleware( options, next ) {
	if ( ! reportsPostActivity() || ! isPostActivityRequest( options ) ) {
		return next( options );
	}

	requestCount += 1;
	const requestId = `${ Date.now().toString( 36 ) }-${ requestCount }`;
	onPostRequestSent( {
		requestId,
		method: ( options.method ?? 'GET' ).toUpperCase(),
		path: options.path,
		headers: options.headers ?? {},
		body: requestBody( options ),
	} );

	let response;
	try {
		response = await next( { ...options, parse: false } );
	} catch ( thrown ) {
		if ( ! ( thrown instanceof Response ) ) {
			onPostRequestFailed( {
				requestId,
				reason: thrown?.message ?? String( thrown ),
			} );
			throw thrown;
		}
		// `apiFetch` rejects with the response when its status isn't a success.
		const body = await reportCompleted( requestId, thrown );
		throw parseError( options, thrown, body );
	}

	const body = await reportCompleted( requestId, response );
	if ( options.parse === false ) {
		return response;
	}
	if ( response.status === 204 ) {
		return null;
	}
	try {
		return JSON.parse( body );
	} catch {
		throw {
			code: 'invalid_json',
			message: 'The response is not a valid JSON response.',
		};
	}
}

/**
 * Report a response, and return its body as text.
 *
 * @param {string}   requestId The request's ID.
 * @param {Response} response  The response.
 * @return {Promise<string>} The body.
 */
async function reportCompleted( requestId, response ) {
	const body = await response.clone().text();
	onPostRequestCompleted( {
		requestId,
		status: response.status,
		headers: Object.fromEntries( response.headers.entries() ),
		body,
	} );
	return body;
}

/**
 * What `apiFetch` rejects with for an error response.
 *
 * @param {Object}   options  The `apiFetch` options.
 * @param {Response} response The error response.
 * @param {string}   body     Its body.
 * @return {Object|Response} The rejection value.
 */
function parseError( options, response, body ) {
	if ( options.parse === false ) {
		return response;
	}
	try {
		return (
			JSON.parse( body ) ?? {
				code: 'unknown_error',
				message: 'An unknown error occurred.',
			}
		);
	} catch {
		return {
			code: 'invalid_json',
			message: 'The response is not a valid JSON response.',
		};
	}
}

/**
 * The request's body as text, or null if it has none or isn't text.
 *
 * @param {Object} options The `apiFetch` options.
 * @return {string|null} The body.
 */
function requestBody( options ) {
	if ( options.data !== undefined ) {
		return JSON.stringify( options.data );
	}
	return typeof options.body === 'string' ? options.body : null;
}
