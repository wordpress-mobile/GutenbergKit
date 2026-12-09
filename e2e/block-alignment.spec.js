import { test, expect } from '@playwright/test';
import EditorPage from './editor-page';

test.describe( 'Block Alignment', () => {
	// The wp-env theme defines content and wide sizes, so root blocks should
	// offer its wide and full alignments.
	for ( const [ alignment, value ] of [
		[ 'Wide width', 'wide' ],
		[ 'Full width', 'full' ],
	] ) {
		test( `should align an image block to ${ value }`, async ( {
			page,
		} ) => {
			const editor = new EditorPage( page );
			await editor.setup();

			await editor.insertBlock( 'core/image' );
			await editor.selectBlock( 0 );
			const menu = await editor.openBlockAlignment();
			const item = menu.getByRole( 'menuitemradio', {
				name: alignment,
			} );
			await expect( item ).toBeEnabled();
			await item.click();

			expect( await editor.getBlockAttribute( 0, 'align' ) ).toBe(
				value
			);
		} );
	}
} );
