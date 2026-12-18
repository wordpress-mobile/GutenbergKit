import { test, expect } from '@playwright/test';
import EditorPage from './editor-page';

const words = Array.from( { length: 400 }, ( _, i ) => `word${ i }` );

test( 'should keep the caret above the toolbar when the keyboard shortens the page', async ( {
	page,
} ) => {
	await page.setViewportSize( { width: 402, height: 724 } );
	const editor = new EditorPage( page );
	await editor.setup( {
		post: {
			content: `<!-- wp:paragraph --><p>${ words.join(
				' '
			) }</p><!-- /wp:paragraph -->`,
		},
	} );

	await page.mouse.click( 200, 600 );
	const getCaretBottom = () =>
		page.locator( 'body' ).evaluate( ( body ) => {
			const selection = body.ownerDocument.defaultView.getSelection();
			return selection.rangeCount
				? selection.getRangeAt( 0 ).getClientRects()[ 0 ].bottom
				: undefined;
		} );
	expect( await getCaretBottom() ).toBeGreaterThan( 423 );

	await page.setViewportSize( { width: 402, height: 423 } );

	// The caret ends right above the space `scroll-padding-bottom` reserves.
	await expect.poll( getCaretBottom ).toBeLessThanOrEqual( 423 - 56 );
	expect( await getCaretBottom() ).toBeGreaterThan( 423 - 56 - 2 );
} );
