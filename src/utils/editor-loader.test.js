import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { loadEditorAssets } from './editor-loader.js';
import { getGBKit } from './bridge.js';

vi.mock( './bridge.js' );
vi.mock( './logger.js' );

describe( 'loadEditorAssets', () => {
	let loadedIds;

	beforeEach( () => {
		loadedIds = [];

		// Record each asset instead of loading it, and settle external ones.
		vi.spyOn( document.body, 'appendChild' ).mockImplementation(
			( node ) => {
				loadedIds.push( node.id );
				if ( node.src || node.href ) {
					node.onload();
				}
				return node;
			}
		);
	} );

	afterEach( () => {
		vi.restoreAllMocks();
	} );

	it( 'excludes core scripts and their inline scripts', async () => {
		await load( `
			<script id="wp-editor-js-translations">wp.i18n.setLocaleData( {} );</script>
			<script id="wp-editor-js-before">window.before = true;</script>
			<script id="wp-editor-js-extra">var wpEditorL10n = {};</script>
			<script src="https://example.com/wp-includes/js/dist/editor.min.js" id="wp-editor-js"></script>
			<script id="wp-editor-js-after">Object.assign( window.wp.editor, window.wp.oldEditor );</script>
			<script src="https://example.com/wp-admin/js/editor.min.js" id="editor-js"></script>
			<script id="editor-js-after">window.wp.oldEditor = window.wp.editor;</script>
		` );

		expect( loadedIds ).toEqual( [] );
	} );

	it( 'excludes Gutenberg plugin scripts and their inline scripts', async () => {
		await load( `
			<script src="https://example.com/wp-content/plugins/gutenberg/build/editor/index.min.js" id="wp-editor-js"></script>
			<script id="wp-editor-js-after">window.after = true;</script>
		` );

		expect( loadedIds ).toEqual( [] );
	} );

	it( 'keeps plugin scripts and their inline scripts', async () => {
		await load( `
			<script id="plugin-js-before">window.before = true;</script>
			<script id="plugin-js-extra">var pluginData = {};</script>
			<script src="https://example.com/wp-content/plugins/plugin/index.js" id="plugin-js"></script>
			<script id="plugin-js-after">window.after = true;</script>
		` );

		expect( loadedIds ).toEqual( [
			'plugin-js-before',
			'plugin-js-extra',
			'plugin-js',
			'plugin-js-after',
		] );
	} );

	it( 'keeps inline scripts registered without a script', async () => {
		await load( `
			<script id="jetpack-blocks-assets-base-url-js-before">var Jetpack_Block_Assets_Base_Url = "";</script>
			<script id="editor-js-after">window.after = true;</script>
		` );

		expect( loadedIds ).toEqual( [
			'jetpack-blocks-assets-base-url-js-before',
			'editor-js-after',
		] );
	} );

	it( 'excludes lodash-js-after without its script', async () => {
		await load( `
			<script id="lodash-js-after">window.lodash = _.noConflict();</script>
		` );

		expect( loadedIds ).toEqual( [] );
	} );

	it( 'excludes only core stylesheets', async () => {
		await load( `
			<link rel="stylesheet" href="https://example.com/wp-includes/css/dist/block-library/style.min.css" id="wp-block-library-css">
			<link rel="stylesheet" href="https://example.com/wp-content/plugins/plugin/style.css" id="plugin-css">
		` );

		expect( loadedIds ).toEqual( [ 'plugin-css' ] );
	} );
} );

function load( scripts ) {
	getGBKit.mockReturnValue( { editorAssets: { scripts: [ scripts ] } } );
	return loadEditorAssets();
}
