import { describe, expect, it } from 'vitest';
import {
	compareVersions,
	parseVersionCatalog,
	setCatalogVersion,
} from './gradle-version-catalog.js';

describe( 'parseVersionCatalog', () => {
	it( 'keys libraries by coordinate in every notation', () => {
		const { libraries, refs } = parseVersionCatalog( `
[versions]
webkit = "1.16.0"
squareup-okhttp3 = '5.5.1'

[libraries]
androidx-webkit = { group = "androidx.webkit", name = "webkit", version.ref = "webkit" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "squareup-okhttp3" }
gson = { module = "com.google.code.gson:gson", version = "2.15.0" }
jsoup = "org.jsoup:jsoup:1.24.1"
` );

		expect( Object.fromEntries( libraries ) ).toEqual( {
			'androidx.webkit:webkit': '1.16.0',
			'com.squareup.okhttp3:okhttp': '5.5.1',
			'com.google.code.gson:gson': '2.15.0',
			'org.jsoup:jsoup': '1.24.1',
		} );
		expect( Object.fromEntries( refs ) ).toEqual( {
			'androidx.webkit:webkit': 'webkit',
			'com.squareup.okhttp3:okhttp': 'squareup-okhttp3',
		} );
	} );

	it( 'maps libraries without a version to null', () => {
		const { libraries } = parseVersionCatalog( `
[libraries]
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
` );

		expect( libraries.get( 'androidx.compose.ui:ui' ) ).toBeNull();
	} );

	it( 'reads rich versions', () => {
		const { versions, libraries } = parseVersionCatalog( `
[versions]
kotlin = { strictly = "2.4.21" }

[libraries]
coroutines = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-android", version = { require = "1.11.0" } }
` );

		expect( versions.get( 'kotlin' ) ).toBe( '2.4.21' );
		expect(
			libraries.get( 'org.jetbrains.kotlinx:kotlinx-coroutines-android' )
		).toBe( '1.11.0' );
	} );

	it( 'reports a version.ref with no matching version', () => {
		const { libraries, unresolved } = parseVersionCatalog( `
[versions]

[libraries]
androidx-webkit = { group = "androidx.webkit", name = "webkit", version.ref = "renamed" }
` );

		expect( libraries.size ).toBe( 0 );
		expect( unresolved ).toEqual( [
			{ coordinate: 'androidx.webkit:webkit', ref: 'renamed' },
		] );
	} );

	it( 'ignores comments, other sections, and keys outside a section', () => {
		const { versions, libraries } = parseVersionCatalog( `
stray = "1.0"
# webkit = "9.9.9"
[versions]
webkit = "1.16.0" # pinned until WordPress-Android moves

[plugins]
agp = { id = "com.android.library", version = "9.3.1" }
` );

		expect( Object.fromEntries( versions ) ).toEqual( {
			webkit: '1.16.0',
		} );
		expect( libraries.size ).toBe( 0 );
	} );
} );

describe( 'setCatalogVersion', () => {
	const catalog = `[versions]
webkit = "1.16.0"
kotlinx-coroutines = '1.11.0' # follows WordPress-Android
rich = { strictly = "1.0" }

[plugins]
webkit = { id = "example", version = "1.16.0" }
`;

	it( 'replaces only the matching [versions] line, keeping quotes and comments', () => {
		const updated = setCatalogVersion(
			setCatalogVersion( catalog, 'webkit', '1.18.0' ),
			'kotlinx-coroutines',
			'1.12.0'
		);

		expect( updated ).toBe(
			catalog
				.replace( 'webkit = "1.16.0"', 'webkit = "1.18.0"' )
				.replace( "'1.11.0'", "'1.12.0'" )
		);
	} );

	it.each( [ 'missing', 'rich' ] )( 'throws for a %s version', ( key ) => {
		expect( () => setCatalogVersion( catalog, key, '2.0' ) ).toThrow(
			`No plain '${ key }' version under [versions].`
		);
	} );
} );

describe( 'compareVersions', () => {
	it.each( [
		[ '1.18.0', '1.16.0' ],
		[ '1.10.0', '1.9.0' ],
		[ '2026.12.00', '2026.06.01' ],
		[ '1.0.1', '1.0' ],
		[ '1.0', '1.0-rc1' ],
		[ '1.0-rc1', '1.0-beta2' ],
		[ '1.0-beta2', '1.0-alpha9' ],
		[ '1.0-rc2', '1.0-rc1' ],
		[ '37.1', '37' ],
		[ '17', '11' ],
	] )( 'orders %s after %s', ( newer, older ) => {
		expect( compareVersions( newer, older ) ).toBeGreaterThan( 0 );
		expect( compareVersions( older, newer ) ).toBeLessThan( 0 );
	} );

	it.each( [
		[ '1.16.0', '1.16.0' ],
		[ '1.0', '1.0.final' ],
		[ '1.0-RC1', '1.0-rc1' ],
	] )( 'treats %s and %s as equal', ( a, b ) => {
		expect( compareVersions( a, b ) ).toBe( 0 );
	} );
} );
