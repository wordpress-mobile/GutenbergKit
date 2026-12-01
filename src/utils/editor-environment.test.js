import { describe, it, expect, vi, beforeEach } from 'vitest';
import {
	setUpEditorEnvironment,
	installFetchLayers,
} from './editor-environment';
import {
	awaitGBKitGlobal,
	getGBKit,
	editorLoaded,
	logException,
} from './bridge.js';
import { loadEditorAssets } from './editor-loader.js';
import EditorLoadError from '../components/editor-load-error/index.jsx';
import { error } from './logger.js';
import { configureAjax } from './ajax.js';
import { initializeVideoPressAjaxBridge } from './videopress-bridge.js';
import { initializeVideoPressUnsupportedBlock } from './videopress-unsupported.js';
import { initializeWordPressGlobals } from './wordpress-globals.js';
import { configureLocale } from './localization.js';
import { configureAdminGlobals } from './admin-globals.js';
import { configureApiFetch } from './api-fetch.js';
import { initializeEditor } from './editor.jsx';
import { initializeFetchInterceptor } from './fetch-interceptor.js';
import { injectEditorStyles } from './editor-styles.js';
import { installFetchWrappers } from './fetch-chain.js';
import { installXMLHttpRequestRelay } from './xhr-relay.js';

vi.mock( './bridge.js' );
vi.mock( './fetch-interceptor.js' );
vi.mock( './fetch-chain.js' );
vi.mock( './fetch-relay.js' );
vi.mock( './xhr-relay.js' );
vi.mock( './logger.js' );
vi.mock( './editor-styles.js' );
vi.mock( './ajax.js' );
vi.mock( './videopress-bridge.js' );
vi.mock( './videopress-unsupported.js', () => ( {
	initializeVideoPressUnsupportedBlock: vi.fn(),
} ) );

vi.mock( './wordpress-globals.js', () => ( {
	initializeWordPressGlobals: vi.fn(),
} ) );

vi.mock( '../components/editor-load-error/index.jsx', () => ( {
	default: vi.fn(),
} ) );

vi.mock( './editor-loader.js', () => ( {
	loadEditorAssets: vi.fn(),
} ) );

vi.mock( './localization.js', () => ( {
	configureLocale: vi.fn(),
} ) );

vi.mock( './admin-globals.js', () => ( {
	configureAdminGlobals: vi.fn(),
} ) );

vi.mock( './api-fetch.js', () => ( {
	configureApiFetch: vi.fn(),
} ) );

vi.mock( './editor.jsx', () => ( {
	initializeEditor: vi.fn(),
} ) );

describe( 'setUpEditorEnvironment', () => {
	beforeEach( () => {
		vi.clearAllMocks();

		awaitGBKitGlobal.mockResolvedValue( undefined );
		getGBKit.mockReturnValue( { plugins: false } );
		configureLocale.mockResolvedValue( false );
		initializeWordPressGlobals.mockImplementation( () => {} );
		configureApiFetch.mockImplementation( () => {} );
		initializeFetchInterceptor.mockImplementation( () => {} );
		configureAjax.mockImplementation( () => {} );
		initializeVideoPressAjaxBridge.mockImplementation( () => {} );
		initializeEditor.mockImplementation( () => {} );
		EditorLoadError.mockReturnValue( '<div>Error</div>' );
		loadEditorAssets.mockResolvedValue( {
			allowedBlockTypes: [ 'core/paragraph' ],
		} );
	} );

	it( 'executes initialization sequence in correct order', async () => {
		const callOrder = [];
		getGBKit.mockReturnValue( { plugins: true } );

		awaitGBKitGlobal.mockImplementation( () => {
			callOrder.push( 'awaitGBKitGlobal' );
			return Promise.resolve();
		} );

		initializeFetchInterceptor.mockImplementation( () => {
			callOrder.push( 'initializeFetchInterceptor' );
		} );

		installXMLHttpRequestRelay.mockImplementation( () => {
			callOrder.push( 'installXMLHttpRequestRelay' );
		} );

		configureLocale.mockImplementation( () => {
			callOrder.push( 'configureLocale' );
			return Promise.resolve();
		} );

		injectEditorStyles.mockImplementation( () => {
			callOrder.push( 'injectEditorStyles' );
		} );

		configureAdminGlobals.mockImplementation( () => {
			callOrder.push( 'configureAdminGlobals' );
		} );

		initializeWordPressGlobals.mockImplementation( () => {
			callOrder.push( 'loadRemainingGlobals' );
		} );

		configureApiFetch.mockImplementation( () => {
			callOrder.push( 'configureApiFetch' );
		} );

		configureAjax.mockImplementation( () => {
			callOrder.push( 'configureAjax' );
		} );

		initializeVideoPressAjaxBridge.mockImplementation( () => {
			callOrder.push( 'initializeVideoPressAjaxBridge' );
		} );

		initializeVideoPressUnsupportedBlock.mockImplementation( () => {
			callOrder.push( 'initializeVideoPressUnsupportedBlock' );
		} );

		initializeEditor.mockImplementation( () => {
			callOrder.push( 'initializeEditor' );
		} );

		await setUpEditorEnvironment();

		expect( callOrder ).toEqual( [
			'awaitGBKitGlobal',
			'initializeFetchInterceptor',
			'installXMLHttpRequestRelay',
			'configureLocale',
			'injectEditorStyles',
			'configureAdminGlobals',
			'loadRemainingGlobals',
			'configureApiFetch',
			'configureAjax',
			'initializeVideoPressAjaxBridge',
			'initializeVideoPressUnsupportedBlock',
			'initializeEditor',
		] );
	} );

	it( 'applies the resolved text direction to the admin globals', async () => {
		configureLocale.mockResolvedValue( true );

		await setUpEditorEnvironment();

		expect( configureAdminGlobals ).toHaveBeenCalledWith( true );
	} );

	it( 'loads plugins when plugins enabled', async () => {
		getGBKit.mockReturnValue( { plugins: true } );

		const allowedTypes = [ 'core/paragraph', 'core/heading', 'core/image' ];
		loadEditorAssets.mockResolvedValue( {
			allowedBlockTypes: allowedTypes,
		} );

		await setUpEditorEnvironment();

		expect( loadEditorAssets ).toHaveBeenCalledTimes( 1 );
	} );

	it( 'skips plugin loading when plugins configuration is disabled', async () => {
		getGBKit.mockReturnValue( { plugins: false } );

		await setUpEditorEnvironment();

		expect( loadEditorAssets ).not.toHaveBeenCalled();
	} );

	it( 'skips plugin loading when plugins configuration is undefined', async () => {
		getGBKit.mockReturnValue( {} );

		await setUpEditorEnvironment();

		expect( loadEditorAssets ).not.toHaveBeenCalled();
	} );

	it( 'handles errors during initialization', async () => {
		const testError = new Error( 'Initialization failed' );
		awaitGBKitGlobal.mockRejectedValue( testError );

		await setUpEditorEnvironment();

		expect( logException ).toHaveBeenCalledWith( testError, {
			isHandled: true,
			handledBy: 'setUpEditorEnvironment',
		} );
		expect( error ).toHaveBeenCalledWith(
			'Error initializing editor',
			testError
		);
		expect( EditorLoadError ).toHaveBeenCalledWith( {
			error: testError,
		} );
		expect( document.body.innerHTML ).toBe( '<div>Error</div>' );
		expect( editorLoaded ).toHaveBeenCalledTimes( 1 );
	} );

	it( 'handles errors during locale configuration', async () => {
		const testError = new Error( 'Locale configuration failed' );
		configureLocale.mockRejectedValue( testError );

		await setUpEditorEnvironment();

		expect( logException ).toHaveBeenCalledWith( testError, {
			isHandled: true,
			handledBy: 'setUpEditorEnvironment',
		} );
		expect( error ).toHaveBeenCalledWith(
			'Error initializing editor',
			testError
		);
		expect( editorLoaded ).toHaveBeenCalledTimes( 1 );
	} );

	it.each( [
		[
			'synchronous',
			( testError ) =>
				initializeEditor.mockImplementation( () => {
					throw testError;
				} ),
		],
		[
			'asynchronous',
			( testError ) => initializeEditor.mockRejectedValue( testError ),
		],
	] )(
		'handles %s errors during editor initialization',
		async ( _, mockFailure ) => {
			const testError = new Error( 'Editor initialization failed' );
			mockFailure( testError );

			await setUpEditorEnvironment();

			expect( logException ).toHaveBeenCalledWith( testError, {
				isHandled: true,
				handledBy: 'setUpEditorEnvironment',
			} );
			expect( error ).toHaveBeenCalledWith(
				'Error initializing editor',
				testError
			);
			expect( EditorLoadError ).toHaveBeenCalledWith( {
				error: testError,
			} );
			expect( document.body.innerHTML ).toBe( '<div>Error</div>' );
			expect( editorLoaded ).toHaveBeenCalledTimes( 1 );
		}
	);

	it( 'initializes VideoPress bridge when videopress/video is not in allowed block types', async () => {
		getGBKit.mockReturnValue( { plugins: true } );
		loadEditorAssets.mockResolvedValue( {
			allowedBlockTypes: [ 'core/paragraph', 'core/heading' ],
		} );

		await setUpEditorEnvironment();

		expect( configureAjax ).toHaveBeenCalledTimes( 1 );
		expect( initializeVideoPressAjaxBridge ).toHaveBeenCalledTimes( 1 );
		expect( initializeVideoPressUnsupportedBlock ).toHaveBeenCalledTimes(
			1
		);
	} );

	it( 'skips VideoPress bridge when videopress/video is in allowed block types', async () => {
		getGBKit.mockReturnValue( { plugins: true } );
		loadEditorAssets.mockResolvedValue( {
			allowedBlockTypes: [ 'core/paragraph', 'videopress/video' ],
		} );

		await setUpEditorEnvironment();

		expect( configureAjax ).toHaveBeenCalledTimes( 1 );
		expect( initializeVideoPressAjaxBridge ).not.toHaveBeenCalled();
		expect( initializeVideoPressUnsupportedBlock ).not.toHaveBeenCalled();
	} );

	it( 'initializes VideoPress bridge when allowed block types is undefined', async () => {
		getGBKit.mockReturnValue( { plugins: false } );

		await setUpEditorEnvironment();

		expect( configureAjax ).toHaveBeenCalledTimes( 1 );
		expect( initializeVideoPressAjaxBridge ).toHaveBeenCalledTimes( 1 );
	} );

	it( 'skips the VideoPress placeholder when plugins are disabled', async () => {
		getGBKit.mockReturnValue( { plugins: false } );

		await setUpEditorEnvironment();

		expect( initializeVideoPressUnsupportedBlock ).not.toHaveBeenCalled();
	} );

	it( 'installs the VideoPress placeholder when plugin loading fails', async () => {
		getGBKit.mockReturnValue( { plugins: true } );
		loadEditorAssets.mockRejectedValue( new Error( 'Network error' ) );

		await setUpEditorEnvironment();

		expect( initializeVideoPressUnsupportedBlock ).toHaveBeenCalledTimes(
			1
		);
	} );

	it( 'returns a promise that resolves when initialization completes', async () => {
		const result = setUpEditorEnvironment();

		expect( result ).toBeInstanceOf( Promise );
		await expect( result ).resolves.toBeUndefined();
	} );

	it( 'logs exception when plugin loading fails', async () => {
		getGBKit.mockReturnValue( { plugins: true } );

		const testError = new Error( 'Asset loading failed' );
		loadEditorAssets.mockRejectedValue( testError );

		await setUpEditorEnvironment();

		expect( logException ).toHaveBeenCalledWith( testError, {
			isHandled: true,
			handledBy: 'loadPluginsIfEnabled',
		} );
		expect( initializeEditor ).toHaveBeenCalledWith( {
			allowedBlockTypes: undefined,
			pluginLoadFailed: true,
		} );
	} );
} );

describe( 'installFetchLayers', () => {
	let order;

	beforeEach( () => {
		vi.clearAllMocks();
		order = [];
		installFetchWrappers.mockImplementation( () => order.push( 'relay' ) );
		initializeFetchInterceptor.mockImplementation( () =>
			order.push( 'network log' )
		);
	} );

	// Each layer wraps whatever `fetch` it finds, so the one installed last is
	// outermost and sees a request first.
	it( 'puts the network log outside the relay, so it records the request the editor made', () => {
		getGBKit.mockReturnValue( {
			restRelay: { endpoint: 'gbk-rest://relay/fetch' },
		} );

		installFetchLayers();

		expect( order ).toEqual( [ 'relay', 'network log' ] );
	} );

	it( 'puts the network log inside the relay when native code reports relayed requests', () => {
		getGBKit.mockReturnValue( {
			restRelay: {
				endpoint: 'gbk-rest://relay/fetch',
				reportsRequests: true,
			},
		} );

		installFetchLayers();

		expect( order ).toEqual( [ 'network log', 'relay' ] );
	} );
} );
