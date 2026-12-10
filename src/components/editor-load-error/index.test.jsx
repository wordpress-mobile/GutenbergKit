import { afterEach, describe, it, expect, vi } from 'vitest';
import { __ } from '@wordpress/i18n';
import EditorLoadError from '.';

vi.mock( '@wordpress/i18n', () => ( {
	__: vi.fn( ( text ) => text ),
} ) );

describe( 'EditorLoadError', () => {
	afterEach( () => {
		__.mockReset();
	} );

	it( 'renders its translated strings as text', () => {
		__.mockImplementation( ( text ) =>
			text === 'Editor load error' ? 'Fehler <b>laden</b> & mehr' : text
		);

		document.body.innerHTML = EditorLoadError( { error: 'Failed' } );

		const heading = document.querySelector( 'h1' );
		expect( heading.textContent ).toBe( 'Fehler <b>laden</b> & mehr' );
		expect( heading.querySelector( 'b' ) ).toBeNull();
	} );

	it( 'renders the error message as text', () => {
		document.body.innerHTML = EditorLoadError( {
			error: new Error( '</pre><img src="x" onerror="alert(1)">' ),
		} );

		expect( document.querySelector( 'img' ) ).toBeNull();
		expect( document.querySelector( 'pre' ).textContent ).toBe(
			'</pre><img src="x" onerror="alert(1)">'
		);
	} );
} );
