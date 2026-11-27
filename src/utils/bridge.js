import parseException from './exception-parser';
import { debug, error } from './logger';
import { isDevMode } from './dev-mode';

/**
 * Generic function to dispatch messages to both Android and iOS bridges.
 *
 * @param {string} methodName The name of the method to call on the native side.
 * @param {Object} args       Arguments object to pass to the method.
 *
 * @return {void}
 */
function dispatchToBridge( methodName, args = {} ) {
	debug( `Bridge event: ${ methodName }`, args );

	// Android bridge - accepts only strings, so the message is serialized
	if ( window.editorDelegate ) {
		window.editorDelegate.postMessage(
			JSON.stringify( { message: methodName, body: args } )
		);
	}

	// iOS webkit bridge - use the message object directly
	if ( window.webkit ) {
		window.webkit.messageHandlers.editorDelegate.postMessage( {
			message: methodName,
			body: args,
		} );
	}
}

/**
 * Notifies the native host that the editor has loaded.
 *
 * @return {void}
 */
export function editorLoaded() {
	dispatchToBridge( 'onEditorLoaded', {} );
}

/**
 * Notifies the native host that the editor is no longer usable.
 *
 * Dispatched when `EditorErrorBoundary` catches an error, which
 * unmounts the editor and tears down the `window.editor` bridge methods.
 * The host must stop calling those methods until the editor reloads.
 *
 * @return {void}
 */
export function editorUnavailable() {
	dispatchToBridge( 'onEditorUnavailable', {} );
}

/**
 * Notifies the native host that the editor content has changed.
 *
 * @return {void}
 */
export function onEditorContentChanged() {
	dispatchToBridge( 'onEditorContentChanged', {} );
}

/**
 * Notifies the native host that the editor history stack has changed.
 *
 * @param {boolean} hasUndo Whether the editor has undo history.
 * @param {boolean} hasRedo Whether the editor has redo history.
 *
 * @return {void}
 */
export function onEditorHistoryChanged( hasUndo, hasRedo ) {
	dispatchToBridge( 'onEditorHistoryChanged', { hasUndo, hasRedo } );
}

/**
 * Notifies the native host that the post's save availability has changed.
 *
 * @param {boolean} isSaveable     Whether the post has content worth saving.
 * @param {boolean} isSavingLocked Whether saving is locked, e.g. by an upload in progress.
 *
 * @return {void}
 */
export function onEditorSaveAvailabilityChanged( isSaveable, isSavingLocked ) {
	dispatchToBridge( 'onEditorSaveAvailabilityChanged', {
		isSaveable,
		isSavingLocked,
	} );
}

/**
 * Notifies the native host that the featured image has changed.
 *
 * @param {number} [mediaID] The featured image ID.
 *
 * @return {void}
 */
export function onEditorFeaturedImageChanged( mediaID ) {
	dispatchToBridge( 'onEditorFeaturedImageChanged', { mediaID } );
}

/**
 * Notifies the native host that blocks have changed.
 *
 * @param {boolean} [isEmpty=false] Whether the editor is empty.
 *
 * @return {void}
 */
export function onBlocksChanged( isEmpty = false ) {
	dispatchToBridge( 'onBlocksChanged', { isEmpty } );
}

/**
 * Requests the native host to show the block picker.
 *
 * The BlockInserterBridge component maintains the current inserter state
 * at window.blockInserter, which automatically stays in sync with the editor
 * via WordPress hooks (useInsertionPoint and useBlockTypesState).
 *
 * The sections array is preprocessed by preprocessBlockTypesForNativeInserter()
 * which handles ordering, contextual filtering, and localized section names.
 *
 * @param {Object} sourceRect The rectangle coordinates of the source element that triggered the inserter.
 *
 * @return {void}
 */
export function showBlockInserter( sourceRect ) {
	if ( ! window.blockInserter ) {
		debug(
			'BlockInserterBridge not available. Ensure editor is initialized.'
		);
		return;
	}

	dispatchToBridge( 'showBlockInserter', {
		sections: window.blockInserter.sections,
		patterns: window.blockInserter.patterns,
		patternCategories: window.blockInserter.patternCategories,
		sourceRect,
	} );
}

/**
 * Requests the native host to open the Media Library
 *
 * @param {import('../hooks/use-media-upload').MediaUploadConfig} config Media Library configuration.
 *
 * @return {void}
 */
export function openMediaLibrary( config ) {
	dispatchToBridge( 'openMediaLibrary', config );
}

/**
 * Notifies the native host that an autocompleter was triggered.
 *
 * @param {string} type The type of autocompleter that was triggered (e.g. 'at-symbol', 'plus-symbol').
 *
 * @return {void}
 */
export function onAutocompleterTriggered( type ) {
	dispatchToBridge( 'onAutocompleterTriggered', { type } );
}

/**
 * Notifies the native host that a modal dialog has opened.
 *
 * @param {string} dialogType The type of modal dialog that opened (e.g. 'block-inserter', 'media-library').
 *
 * @return {void}
 */
export function onModalDialogOpened( dialogType ) {
	dispatchToBridge( 'onModalDialogOpened', { dialogType } );
}

/**
 * Notifies the native host that a modal dialog has closed.
 *
 * @param {string} dialogType The type of modal dialog that closed (e.g. 'block-inserter', 'media-library').
 *
 * @return {void}
 */
export function onModalDialogClosed( dialogType ) {
	dispatchToBridge( 'onModalDialogClosed', { dialogType } );
}

/**
 * Notifies the native host about a network request and its response.
 *
 * @param {Object}      requestData                 The network request data.
 * @param {string}      requestData.url             The request URL.
 * @param {string}      requestData.method          The HTTP method (GET, POST, etc.).
 * @param {Object|null} requestData.requestHeaders  The request headers object.
 * @param {string|null} requestData.requestBody     The request body.
 * @param {number}      requestData.status          The HTTP response status code.
 * @param {string}      requestData.statusText      The HTTP response status text (e.g., "OK", "Not Found").
 * @param {Object|null} requestData.responseHeaders The response headers object.
 * @param {string|null} requestData.responseBody    The response body.
 * @param {number}      requestData.duration        The request duration in milliseconds.
 *
 * @return {void}
 */
export function onNetworkRequest( requestData ) {
	dispatchToBridge( 'onNetworkRequest', requestData );
}

/**
 * Notifies the native host that the post changed, with the whole post as the
 * editor has it. Sent only when the host set `reportsPostActivity`.
 *
 * @param {Object} post The post in the REST API's edit shape: the persisted
 *                      record with the unsaved edits over it.
 *
 * @return {void}
 */
export function onPostChanged( post ) {
	dispatchToBridge( 'onPostChanged', { post } );
}

/**
 * Notifies the native host that the editor sent a request for the post. Sent
 * only when the host set `reportsPostActivity`.
 *
 * @param {Object}      request           The request.
 * @param {string}      request.requestId The editor's ID for the request, given again with its outcome.
 * @param {string}      request.method    The HTTP method.
 * @param {string}      request.path      The REST API path with its query.
 * @param {Object}      request.headers   The headers the editor set. The site credential isn't among them.
 * @param {string|null} request.body      The body, if it's text.
 *
 * @return {void}
 */
export function onPostRequestSent( request ) {
	dispatchToBridge( 'onPostRequestSent', request );
}

/**
 * Notifies the native host of the response to a request it was told about
 * with `onPostRequestSent`, whatever its status.
 *
 * @param {Object} response           The response.
 * @param {string} response.requestId The request's ID.
 * @param {number} response.status    The HTTP status code.
 * @param {Object} response.headers   The response headers.
 * @param {string} response.body      The body.
 *
 * @return {void}
 */
export function onPostRequestCompleted( response ) {
	dispatchToBridge( 'onPostRequestCompleted', response );
}

/**
 * Notifies the native host that a request it was told about with
 * `onPostRequestSent` got no response, such as when the device is offline.
 *
 * @param {Object} failure           The failure.
 * @param {string} failure.requestId The request's ID.
 * @param {string} failure.reason    Why it failed.
 *
 * @return {void}
 */
export function onPostRequestFailed( failure ) {
	dispatchToBridge( 'onPostRequestFailed', failure );
}

/**
 * @typedef GBKitConfig
 *
 * @property {boolean}   [themeStyles]            Controls if theme styles are applied to the editor.
 * @property {string}    [siteURL]                The site's home URL.
 * @property {string}    [siteApiRoot]            The root URL of the site's API.
 * @property {string[]}  [siteApiNamespace]       The namespace of the site's API; if multiple namespaces are provided, the first one is used as the default.
 * @property {string[]}  [namespaceExcludedPaths] The paths that should not be namespaced.
 * @property {string}    [authHeader]             The authentication header. Absent when `restRelay` is set: native code adds it to relayed requests.
 * @property {string[]}  [authHeaderDomains]      Places the authentication header may be sent to, besides the site and its API: a host, or `*.` and a domain for it and its subdomains.
 * @property {string}    [hideTitle]              Whether to hide the title.
 * @property {Post}      [post]                   The post data.
 * @property {boolean}   [enableNetworkLogging]   Enables logging of all network requests/responses to the native host via onNetworkRequest bridge method.
 * @property {boolean}   [reportsPostActivity]    The editor saves the post itself, and reports each change to the post and each request for it to the native host.
 * @property {string}    [nativeUploadScheme]     iOS: the URL scheme native media uploads are sent over. Takes precedence over the loopback server.
 * @property {number}    [nativeUploadPort]       Android: port the local HTTP server is listening on. If absent, the native upload override is not activated.
 * @property {string}    [nativeUploadToken]      Per-session token every native upload request must carry: to the upload scheme (iOS) or the local upload server (Android).
 * @property {RestRelay} [restRelay]              iOS: where native code relays the page's requests. If absent, requests go straight from the page.
 */

/**
 * Where the native REST relay is.
 *
 * @typedef {Object} RestRelay
 * @property {string}  endpoint          The URL each request to another origin is sent to, with that request's URL in the `url` query parameter.
 * @property {boolean} [reportsRequests] Whether native code reports each relayed request to the host itself, so the page leaves it out of its network log.
 * @property {string}  [token]           Per-session token every relayed request must carry.
 */

/**
 * Default values used when the native host omits fields from the post payload.
 * Centralized here so all consumers (getPost, getPostReference) agree on the
 * fallback contract.
 */
export const POST_FALLBACKS = {
	id: -1,
	type: 'post',
	restBase: 'posts',
	restNamespace: 'wp/v2',
	status: 'draft',
};

/**
 * Retrieves the native-host-provided GBKit object or returns an empty object
 * if the host has not injected one.
 *
 * @return {GBKitConfig} The GBKit object.
 */
export function getGBKit() {
	return window.GBKit || {};
}

/**
 * @typedef {Object} Post
 * @property {string} [title]       The title of the post.
 * @property {string} [content]     The content of the post.
 * @property {string} type          The type of the post.
 * @property {string} restBase      The REST API base path for this post type.
 * @property {string} restNamespace The REST API namespace for this post type.
 * @property {number} id            The ID of the post.
 * @property {number} [author]      The author ID of the post.
 * @property {string} [status]      The status of the post.
 */

/**
 * @typedef {Object} PostReference
 * @property {number} id            The ID of the post.
 * @property {string} type          The type of the post.
 * @property {string} restBase      The REST API base path for this post type.
 * @property {string} restNamespace The REST API namespace for this post type.
 */

/**
 * Returns the identifiers of a post from the host's payload, with
 * `POST_FALLBACKS` applied to the fields it omits.
 *
 * @param {Object} [post] The `post` payload of the GBKit object.
 * @return {PostReference} The post's identifiers.
 */
export function getPostReference( post ) {
	return {
		id: post?.id || POST_FALLBACKS.id,
		type: post?.type || POST_FALLBACKS.type,
		restBase: post?.restBase || POST_FALLBACKS.restBase,
		restNamespace: post?.restNamespace || POST_FALLBACKS.restNamespace,
	};
}

/**
 * Returns the REST path of a post, e.g. `/wp/v2/posts/1`.
 *
 * @param {PostReference} post The post.
 * @return {string} The path.
 */
export function getPostPath( { id, restBase, restNamespace } ) {
	return `/${ restNamespace }/${ restBase }/${ id }`;
}

/**
 * Requests the latest persisted content from the native host.
 *
 * Used during editor initialization to recover content after WebView refresh.
 * The native host maintains the authoritative content via autosave events.
 *
 * @return {Promise<{title: string, content: string}|null>} The latest content or null if unavailable.
 */
export async function requestLatestContent() {
	if ( window.webkit?.messageHandlers?.requestLatestContent ) {
		try {
			return await window.webkit.messageHandlers.requestLatestContent.postMessage(
				{}
			);
		} catch ( err ) {
			error( 'Failed to request content from iOS host', err );
			return null;
		}
	}

	if ( window.editorDelegate ) {
		try {
			return (
				( await requestFromAndroidHost( 'requestLatestContent' ) ) ??
				null
			);
		} catch ( err ) {
			error( 'Failed to request content from Android host', err );
			return null;
		}
	}

	return null;
}

let androidRequestCount = 0;

/**
 * Posts a request to the Android bridge and resolves with the result of its
 * reply. Native code replies to every request it receives, tagged with the
 * request's `id`.
 *
 * There is deliberately no timeout: resolving without the host's content would
 * start the editor from stale content, which is worse than waiting.
 *
 * @param {string} message The request's message name.
 *
 * @return {Promise<?Object>} The reply's result.
 */
function requestFromAndroidHost( message ) {
	const delegate = window.editorDelegate;
	const id = ++androidRequestCount;

	return new Promise( ( resolve ) => {
		function onReply( event ) {
			let reply;
			try {
				reply = JSON.parse( event.data );
			} catch {
				return;
			}
			if ( reply?.message !== message || reply.body?.id !== id ) {
				return;
			}
			delegate.removeEventListener( 'message', onReply );
			resolve( reply.body.result );
		}

		delegate.addEventListener( 'message', onReply );
		delegate.postMessage( JSON.stringify( { message, body: { id } } ) );
	} );
}

/**
 * Retrieves the current post data from the native host
 *
 * Requests the latest content from the native host first. When the host
 * provides none, including when no native bridge is available (e.g., dev mode),
 * falls back to `window.GBKit.post`: the content the editor was opened with,
 * which is stale once the editor reloads after edits.
 *
 * @return {Promise<Post>} The post object.
 */
export async function getPost() {
	const { post } = getGBKit();

	const hostContent = await requestLatestContent();

	if ( hostContent ) {
		debug( 'Using content from native host' );
		const reference = getPostReference( post );
		const { title, content } = hostContent;
		return {
			...reference,
			status: getPostStatus( reference.id, post?.status, title, content ),
			title: { raw: title },
			content: { raw: content },
		};
	}

	if ( post ) {
		debug( 'Native bridge unavailable, using GBKit initial content' );
		const reference = getPostReference( post );
		const title = decodeURIComponent( post.title );
		const content = decodeURIComponent( post.content );
		return {
			...reference,
			status: getPostStatus( reference.id, post.status, title, content ),
			title: { raw: title },
			content: { raw: content },
		};
	}

	// Fallback to default empty post
	return {
		...POST_FALLBACKS,
		status: 'auto-draft',
		title: { raw: '' },
		content: { raw: '' },
	};
}

/**
 * Returns the status to seed the post with.
 *
 * An empty post the server doesn't have yet is an auto-draft, as WP Admin seeds
 * new posts, so core treats it as new. A local draft keeps the host's status,
 * as core blanks the title of auto-drafts and applies the post type's template
 * to them. The status stays local: the editor never saves the post, and no
 * bridge message sends it to the host.
 *
 * @param {number} id       The post ID.
 * @param {string} [status] The status the host sent.
 * @param {string} title    The post title.
 * @param {string} content  The post content.
 * @return {string} The status.
 */
function getPostStatus( id, status, title, content ) {
	if ( id === POST_FALLBACKS.id && ! title?.trim() && ! content?.trim() ) {
		return 'auto-draft';
	}

	return status || POST_FALLBACKS.status;
}

/**
 * Logs an error to the host app.
 *
 * @param {Error}   exception                     The exception object to be logged.
 * @param {Object}  [options]                     Additional options.
 * @param {Object}  [options.context]             Additional context to be logged.
 * @param {Object}  [options.tags]                Additional tags to be logged.
 * @param {boolean} [options.isHandled=false]     Whether the error is handled.
 * @param {string}  [options.handledBy='Unknown'] The name of the error handler.
 *
 * @return {void}
 */
export function logException(
	exception,
	{ context, tags, isHandled, handledBy } = {
		context: {},
		tags: {},
		isHandled: false,
		handledBy: 'Unknown',
	}
) {
	const parsedException = {
		...parseException( exception, { context, tags } ),
		isHandled,
		handledBy,
	};

	dispatchToBridge( 'onEditorExceptionLogged', parsedException );
}

/**
 * Waits for the GBKit global to be available.
 *
 * @param {number} timeoutMs Timeout in milliseconds after which to reject.
 *
 * @return {Promise<void>} Promise that resolves with GBKit config or rejects after timeout.
 */
export function awaitGBKitGlobal( timeoutMs = 3000 ) {
	return new Promise( ( resolve, reject ) => {
		const startTime = Date.now();

		const checkGBKit = () => {
			if ( window.GBKit ) {
				resolve();
				return;
			}

			if ( Date.now() - startTime >= timeoutMs ) {
				// In development mode, bypass the GBKit requirement allowing the editor
				// to load without the native bridge to simplify testing.
				if ( isDevMode() ) {
					resolve();
					return;
				}

				reject(
					new Error( 'GBKit global not available after timeout' )
				);
				return;
			}

			setTimeout( checkGBKit, 100 );
		};

		checkGBKit();
	} );
}
