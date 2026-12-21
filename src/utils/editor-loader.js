import { getGBKit } from './bridge';
import { error } from './logger';

/**
 * @typedef {Object} EditorAssetConfig
 *
 * @property {string[]} allowedBlockTypes Array of allowed block types provided by the API.
 */

/**
 * Load editor assets injected via the native configuration.
 *
 * The native host pre-fetches plugin/theme assets and injects them into
 * `window.GBKit.editorAssets`. This function reads that data and loads
 * the assets into the document. If no assets are provided, it returns
 * an empty configuration without error.
 *
 * @return {EditorAssetConfig} Editor configuration provided by the native host.
 */
export async function loadEditorAssets() {
	try {
		const { editorAssets } = getGBKit();

		if ( ! editorAssets ) {
			return {};
		}

		return processEditorAssets( editorAssets );
	} catch ( err ) {
		error( 'Error loading editor assets', err );
		throw err;
	}
}

/**
 * Process editor assets and return the configuration
 *
 * @param {Object}   assets                   The assets to process
 * @param {string[]} assets.styles            Array of style assets
 * @param {string[]} assets.scripts           Array of script assets
 * @param {string[]} assets.allowedBlockTypes Array of allowed block types
 *
 * @return {EditorAssetConfig} Processed editor configuration
 */
async function processEditorAssets( assets ) {
	const {
		styles = [],
		scripts = [],
		allowed_block_types: allowedBlockTypes,
	} = assets;

	await loadAssets( [ ...styles, ...scripts ].join( '' ) );

	return { allowedBlockTypes };
}

/**
 * Load the asset files for a block
 *
 * @param {string} html The HTML content to parse for assets.
 *
 * @todo Remove the core and Gutenberg asset filtering once few sites run a
 * Jetpack release older than 15.3, which added the endpoint's `exclude` support.
 * See: https://github.com/Automattic/jetpack/pull/45715
 *
 * @todo Remove the `lodash-js-after` filtering once the editor assets endpoint
 * excludes inline scripts by their parent script rather than by handle prefix.
 */
async function loadAssets( html ) {
	const doc = new window.DOMParser().parseFromString( html, 'text/html' );
	const assets = Array.from(
		doc.querySelectorAll( 'link[rel="stylesheet"],script' )
	);

	/*
	 * Inline scripts precede or follow their script, so collect the excluded
	 * scripts' inline script IDs before filtering.
	 */
	const excludedInlineScriptIds = getCoreOrGutenbergInlineScriptIds( assets );

	const newAssets = assets.filter( ( asset ) => {
		/**
		 * Exclude WordPress core and Gutenberg assets to avoid loading duplicate
		 * assets, which causes editor loading failures.
		 *
		 * Jetpack 15.3 and later exclude these assets from the endpoint response,
		 * but older releases ignore the `exclude` parameter.
		 */
		if ( isCoreOrGutenbergAsset( asset ) ) {
			return false;
		}

		/**
		 * Exclude the inline scripts of excluded core and Gutenberg scripts, which
		 * otherwise run without them. For example, `wp-editor-js-after` throws
		 * when it runs without `wp-editor-js`.
		 */
		if ( excludedInlineScriptIds.has( asset.id ) ) {
			return false;
		}

		/**
		 * WordPress's lodash-js-after inline script calls _.noConflict() to
		 * restore window._ to Underscore.js. GutenbergKit doesn't load
		 * Underscore, so this wipes window._ to undefined. The endpoint excludes
		 * the `lodash` script but keeps this inline script, so the filtering above
		 * misses it.
		 */
		if ( asset.id === 'lodash-js-after' ) {
			return false;
		}

		return !! asset.id;
	} );

	/*
	 * Load each asset in order, as they may depend upon an earlier loaded script.
	 * Stylesheets and Inline Scripts will resolve immediately upon insertion.
	 */
	for ( const newAsset of newAssets ) {
		await loadAsset( newAsset );
	}
}

/**
 * Get the IDs of the inline scripts that belong to core and Gutenberg scripts.
 *
 * WordPress prints a script registered under `handle` with the ID `handle-js`,
 * and its inline scripts with the IDs `handle-js-translations`,
 * `handle-js-before`, `handle-js-extra` and `handle-js-after`.
 *
 * @param {HTMLElement[]} assets The parsed asset elements.
 *
 * @return {Set<string>} The inline script IDs.
 */
function getCoreOrGutenbergInlineScriptIds( assets ) {
	const ids = new Set();

	for ( const asset of assets ) {
		if (
			asset.nodeName !== 'SCRIPT' ||
			! asset.id.endsWith( '-js' ) ||
			! isCoreOrGutenbergAsset( asset )
		) {
			continue;
		}

		for ( const suffix of [ 'translations', 'before', 'extra', 'after' ] ) {
			ids.add( `${ asset.id }-${ suffix }` );
		}
	}

	return ids;
}

/**
 * Determine whether an asset is a WordPress core or Gutenberg plugin file.
 *
 * @param {HTMLElement} asset A parsed `link` or `script` element.
 *
 * @return {boolean} Whether the asset's URL is a core or Gutenberg file.
 */
function isCoreOrGutenbergAsset( asset ) {
	return /wp-(includes|admin)\/(js|css)|plugins\/gutenberg(-core)?\//.test(
		asset.src || asset.href
	);
}

/**
 * Load an asset for a block.
 *
 * This function returns a Promise that will resolve once the asset is loaded,
 * or in the case of Stylesheets and Inline JavaScript, will resolve immediately.
 *
 * @param {HTMLElement} el A HTML Element asset to inject.
 *
 * @return {Promise} Promise which will resolve when the asset is loaded.
 */
function loadAsset( el ) {
	return new Promise( ( resolve ) => {
		/*
		 * Reconstruct the passed element, this is required as inserting the Node directly
		 * won't always fire the required onload events, even if the asset wasn't already loaded.
		 */
		const newNode = document.createElement( el.nodeName );

		[ 'id', 'rel', 'src', 'href', 'type' ].forEach( ( attr ) => {
			if ( el[ attr ] ) {
				newNode[ attr ] = el[ attr ];
			}
		} );

		// Append inline <script> contents.
		if ( el.innerHTML ) {
			newNode.appendChild( document.createTextNode( el.innerHTML ) );
		}

		newNode.onload = () => resolve( true );
		newNode.onerror = () => {
			// TODO: Communicate the error to the user.
			resolve( false );
		};

		document.body.appendChild( newNode );

		// Resolve Stylesheets and Inline JavaScript immediately.
		if (
			'link' === newNode.nodeName.toLowerCase() ||
			( 'script' === newNode.nodeName.toLowerCase() && ! newNode.src )
		) {
			resolve();
		}
	} );
}
