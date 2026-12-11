import { readdirSync, readFileSync } from 'fs';
import { dirname, join } from 'path';
import { fileURLToPath } from 'url';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { parseSync, Visitor } from 'vite';
import { setLocaleData } from '@wordpress/i18n';
import {
	configureLocale,
	HOST_TRANSLATED_STRINGS,
	isRTLLocale,
} from './localization';
import { getGBKit } from './bridge';

vi.mock( './bridge' );
vi.mock( './logger' );

vi.mock( '@wordpress/i18n', () => ( {
	setLocaleData: vi.fn(),
} ) );

// The gettext context separator joining a string's context to its msgid.
const TEXT_DIRECTION_KEY = `text direction${ String.fromCharCode( 4 ) }ltr`;

describe( 'isRTLLocale', () => {
	it.each( [ 'ar', 'fa', 'he', 'ur' ] )(
		'identifies %s as right-to-left',
		( locale ) => {
			expect( isRTLLocale( locale ) ).toBe( true );
		}
	);

	it.each( [ 'en', 'fr', 'ja', 'pt-br', 'zh-cn', 'nl-be' ] )(
		'identifies %s as left-to-right',
		( locale ) => {
			expect( isRTLLocale( locale ) ).toBe( false );
		}
	);

	it( 'matches on the base language subtag for regional variants', () => {
		// No regional RTL bundle ships today, but direction is a property of
		// the language, so a future `ar-dz` bundle must not regress to LTR.
		expect( isRTLLocale( 'ar-dz' ) ).toBe( true );
		expect( isRTLLocale( 'ar_DZ' ) ).toBe( true );
	} );

	it( 'is case insensitive', () => {
		expect( isRTLLocale( 'AR' ) ).toBe( true );
		expect( isRTLLocale( 'He' ) ).toBe( true );
	} );

	it( 'treats missing locales as left-to-right', () => {
		expect( isRTLLocale( undefined ) ).toBe( false );
		expect( isRTLLocale( '' ) ).toBe( false );
	} );
} );

describe( 'configureLocale', () => {
	beforeEach( () => {
		vi.clearAllMocks();
		document.documentElement.removeAttribute( 'lang' );
		document.documentElement.removeAttribute( 'dir' );
		document.body.classList.remove( 'rtl' );
	} );

	it( 'applies right-to-left direction for an RTL locale', async () => {
		getGBKit.mockReturnValue( { locale: 'ar' } );

		await configureLocale();

		expect( document.documentElement.dir ).toBe( 'rtl' );
		expect( document.documentElement.lang ).toBe( 'ar' );
		expect( document.body.classList.contains( 'rtl' ) ).toBe( true );
	} );

	it( 'applies left-to-right direction for an LTR locale', async () => {
		getGBKit.mockReturnValue( { locale: 'fr' } );

		await configureLocale();

		expect( document.documentElement.dir ).toBe( 'ltr' );
		expect( document.documentElement.lang ).toBe( 'fr' );
		expect( document.body.classList.contains( 'rtl' ) ).toBe( false );
	} );

	it( 'defaults to English left-to-right when no locale is provided', async () => {
		getGBKit.mockReturnValue( {} );

		await configureLocale();

		expect( document.documentElement.dir ).toBe( 'ltr' );
		expect( document.documentElement.lang ).toBe( 'en' );
	} );

	it( 'removes a stale rtl body class when switching to an LTR locale', async () => {
		document.body.classList.add( 'rtl' );
		getGBKit.mockReturnValue( { locale: 'en' } );

		await configureLocale();

		expect( document.body.classList.contains( 'rtl' ) ).toBe( false );
	} );

	// `isRTL()` resolves to `_x( 'ltr', 'text direction' )`. The bundles we
	// fetch from the `wp-plugins/gutenberg` GlotPress project don't carry that
	// string — it belongs to core — so it must be injected for the Gutenberg
	// components that branch on direction at runtime.
	it( 'injects the text direction string that backs isRTL()', async () => {
		getGBKit.mockReturnValue( { locale: 'he' } );

		await configureLocale();

		expect( setLocaleData ).toHaveBeenCalledWith( {
			[ TEXT_DIRECTION_KEY ]: [ 'rtl' ],
		} );
	} );

	it( 'injects ltr for left-to-right locales', async () => {
		getGBKit.mockReturnValue( { locale: 'de' } );

		await configureLocale();

		expect( setLocaleData ).toHaveBeenCalledWith( {
			[ TEXT_DIRECTION_KEY ]: [ 'ltr' ],
		} );
	} );

	it( "registers the host's translations of the editor's own strings", async () => {
		getGBKit.mockReturnValue( {
			locale: 'de',
			hostTranslations: {
				offlineIndicator: 'Offline arbeiten',
				// Empty and unknown keys are ignored rather than rendered.
				loadErrorTitle: '',
				keyFromANewerHost: 'Unbekannt',
			},
		} );

		await configureLocale();

		expect( setLocaleData ).toHaveBeenCalledWith(
			{ 'Working Offline': [ 'Offline arbeiten' ] },
			'gutenberg-kit'
		);
	} );
} );

// The English of each host-translated string is written in three places: the
// editor's `__()` call, Android's string resources, and iOS's lookups. A
// mismatch would leave that string in English with nothing reporting it.
describe( 'HOST_TRANSLATED_STRINGS', () => {
	const rootDir = join(
		dirname( fileURLToPath( import.meta.url ) ),
		'../..'
	);
	const read = ( path ) => readFileSync( join( rootDir, path ), 'utf8' );
	const entries = Object.entries( HOST_TRANSLATED_STRINGS );

	it( "covers every string in the editor's own text domain", () => {
		const { msgids } = findHostDomainCalls( join( rootDir, 'src' ) );

		expect( new Set( msgids ) ).toEqual(
			new Set( Object.values( HOST_TRANSLATED_STRINGS ) )
		);
	} );

	// Host translations are registered by msgid alone, so a string with a
	// context or plural forms could never be translated.
	it( "uses only __() in the editor's own text domain", () => {
		const { unsupported } = findHostDomainCalls( join( rootDir, 'src' ) );

		expect( unsupported ).toEqual( [] );
	} );

	it( 'matches the English of the Android string resources', () => {
		const resources = Object.fromEntries(
			Array.from(
				read(
					'android/Gutenberg/src/main/res/values/strings.xml'
				).matchAll( /<string name="(gbk_web_\w+)">([^<]*)<\/string>/g ),
				( [ , name, value ] ) => [ name, value.replace( /\\'/g, "'" ) ]
			)
		);
		const mapped = Object.fromEntries(
			Array.from(
				read(
					'android/Gutenberg/src/main/java/org/wordpress/gutenberg/WebEditorStrings.kt'
				).matchAll( /"(\w+)" to R\.string\.(gbk_web_\w+)/g ),
				( [ , key, name ] ) => [ key, name ]
			)
		);

		for ( const [ key, msgid ] of entries ) {
			expect( resources[ mapped[ key ] ], key ).toBe( msgid );
		}
		expect( Object.keys( mapped ).sort() ).toEqual(
			Object.keys( HOST_TRANSLATED_STRINGS ).sort()
		);
	} );

	it( 'matches the English of the iOS lookups', () => {
		const source = read(
			'ios/Sources/GutenbergKit/Sources/EditorLocalization.swift'
		);
		const values = Object.fromEntries(
			Array.from(
				source.matchAll(
					/"editor\.web\.(\w+)",\s*bundle: bundle,\s*value: "((?:[^"\\]|\\.)*)"/g
				),
				( [ , key, value ] ) => [ key, value.replace( /\\"/g, '"' ) ]
			)
		);
		const sent = Array.from(
			source.matchAll( /"(\w+)": self\[\.(\w+)\]/g ),
			( [ , key, enumCase ] ) => {
				// Each case shares its name with the key the editor reads.
				expect( enumCase ).toBe( key );
				return key;
			}
		);

		for ( const [ key, msgid ] of entries ) {
			expect( values[ key ], key ).toBe( msgid );
		}
		expect( sent.sort() ).toEqual(
			Object.keys( HOST_TRANSLATED_STRINGS ).sort()
		);
	} );
} );

// Argument position of the text domain in each `@wordpress/i18n` function.
const DOMAIN_POSITIONS = { __: 1, _x: 2, _n: 3, _nx: 4 };

/**
 * Collects the editor's calls in the `gutenberg-kit` text domain.
 *
 * @param {string} dir The source directory to search.
 *
 * @return {{msgids: string[], unsupported: string[]}} The msgids passed to
 * `__()`, one per call, and the locations of calls through any other function.
 */
function findHostDomainCalls( dir ) {
	const files = readdirSync( dir, { recursive: true } ).filter(
		( path ) => /\.jsx?$/.test( path ) && ! /\.test\.jsx?$/.test( path )
	);
	const msgids = [];
	const unsupported = [];

	for ( const file of files ) {
		const { program } = parseSync(
			file,
			readFileSync( join( dir, file ), 'utf8' )
		);
		new Visitor( {
			CallExpression( node ) {
				const { name } = node.callee;
				if (
					node.callee.type !== 'Identifier' ||
					! Object.hasOwn( DOMAIN_POSITIONS, name ) ||
					node.arguments[ DOMAIN_POSITIONS[ name ] ]?.value !==
						'gutenberg-kit'
				) {
					return;
				}

				if ( name === '__' ) {
					msgids.push( node.arguments[ 0 ].value );
				} else {
					unsupported.push( `${ file }: ${ name }()` );
				}
			},
		} ).visit( program );
	}

	return { msgids, unsupported };
}
