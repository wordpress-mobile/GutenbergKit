import { describe, it, expect, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { useDispatch, useSelect } from '@wordpress/data';
import VideoPressUnsupported from '.';

vi.mock( '@wordpress/block-editor', () => ( {
	useBlockProps: ( props ) => props,
} ) );

vi.mock( '@wordpress/components', () => ( {
	Button: ( { children, onClick } ) => (
		<button onClick={ onClick }>{ children }</button>
	),
	SandBox: ( { html } ) => <div data-testid="sandbox">{ html }</div>,
	Spinner: () => <div data-testid="spinner" />,
} ) );

vi.mock( '@wordpress/core-data', () => ( { store: 'core' } ) );

vi.mock( '@wordpress/data', () => ( {
	useDispatch: vi.fn(),
	useSelect: vi.fn(),
} ) );

const ORIGINAL_CONTENT =
	'<!-- wp:videopress/video {"guid":"AbC123xy","isPrivate":true} /-->';

describe( 'VideoPressUnsupported', () => {
	let getEmbedPreview;
	let isResolving;
	let invalidateResolution;

	beforeEach( () => {
		getEmbedPreview = vi.fn();
		isResolving = vi.fn().mockReturnValue( false );
		invalidateResolution = vi.fn();
		useSelect.mockImplementation( ( callback ) =>
			callback( () => ( { getEmbedPreview, isResolving } ) )
		);
		useDispatch.mockReturnValue( { invalidateResolution } );
	} );

	it( "requests the preview for the block's guid", () => {
		renderPlaceholder();

		expect( getEmbedPreview ).toHaveBeenCalledWith(
			'https://videopress.com/v/AbC123xy'
		);
	} );

	it( 'shows a spinner while the preview loads', () => {
		getEmbedPreview.mockReturnValue( undefined );

		renderPlaceholder();

		expect( screen.getByTestId( 'spinner' ) ).toBeInTheDocument();
		expect( screen.queryByTestId( 'sandbox' ) ).not.toBeInTheDocument();
	} );

	it( 'renders the preview once loaded', () => {
		getEmbedPreview.mockReturnValue( { html: '<iframe></iframe>' } );

		renderPlaceholder();

		expect( screen.getByTestId( 'sandbox' ) ).toHaveTextContent(
			'<iframe></iframe>'
		);
		expect( screen.queryByTestId( 'spinner' ) ).not.toBeInTheDocument();
	} );

	it.each( [
		[
			"the video's aspect ratio",
			{ width: 600, height: 338 },
			'600 / 338',
		],
		[ '16:9 without a size', {}, '16 / 9' ],
	] )( 'sizes the preview by %s', ( _, size, expected ) => {
		getEmbedPreview.mockReturnValue( {
			html: '<iframe></iframe>',
			...size,
		} );

		renderPlaceholder();

		expect(
			screen.getByTestId( 'sandbox' ).parentElement.style.aspectRatio
		).toBe( expected );
	} );

	it.each( [
		[ 'a failed fetch', false ],
		[
			'a proxy answering with the bare URL',
			{
				provider_name: 'Embed Handler',
				html: 'https://videopress.com/v/AbC123xy',
				scripts: [ '/wp-content/mu-plugins/subscriptions/follow.js' ],
			},
		],
	] )( 'explains %s and offers a retry', ( _, preview ) => {
		getEmbedPreview.mockReturnValue( preview );

		renderPlaceholder();

		expect( screen.queryByTestId( 'spinner' ) ).not.toBeInTheDocument();
		expect( screen.queryByTestId( 'sandbox' ) ).not.toBeInTheDocument();
		expect(
			screen.getByText( 'Sorry, this content could not be embedded.' )
		).toBeInTheDocument();

		fireEvent.click( screen.getByRole( 'button', { name: 'Try again' } ) );

		expect( invalidateResolution ).toHaveBeenCalledWith(
			'getEmbedPreview',
			[ 'https://videopress.com/v/AbC123xy' ]
		);
	} );

	it( 'shows a spinner while retrying a failed preview', () => {
		getEmbedPreview.mockReturnValue( false );
		isResolving.mockReturnValue( true );

		renderPlaceholder();

		expect( screen.getByTestId( 'spinner' ) ).toBeInTheDocument();
		expect(
			screen.queryByRole( 'button', { name: 'Try again' } )
		).not.toBeInTheDocument();
	} );

	it.each( [
		[ 'no guid', '<!-- wp:videopress/video {"id":1} /-->' ],
		[
			'an invalid guid',
			'<!-- wp:videopress/video {"guid":"a/../b"} /-->',
		],
		[ 'no markup', null ],
	] )( 'skips the preview request for %s', ( _, originalContent ) => {
		renderPlaceholder( originalContent );

		expect( getEmbedPreview ).not.toHaveBeenCalled();
		expect( screen.queryByTestId( 'spinner' ) ).not.toBeInTheDocument();
		expect(
			screen.getByText( 'Sorry, this content could not be embedded.' )
		).toBeInTheDocument();
		// Without a guid there is nothing to fetch, so a retry can't help.
		expect(
			screen.queryByRole( 'button', { name: 'Try again' } )
		).not.toBeInTheDocument();
	} );

	it( 'captions the video to explain that its settings are not editable', () => {
		renderPlaceholder();

		expect(
			screen.getByRole( 'figure' ).querySelector( 'figcaption' )
		).toHaveTextContent(
			'Editing VideoPress settings is not yet supported in the app.'
		);
	} );

	describe( 'playback', () => {
		beforeEach( () => {
			getEmbedPreview.mockReturnValue( { html: '<iframe></iframe>' } );
		} );

		it( 'covers the player until the block is tapped', () => {
			const { container } = renderPlaceholder();

			expect( getOverlay( container ) ).toBeInTheDocument();
		} );

		it( 'uncovers the player after the tap that selects the block', () => {
			const { container, rerender } = renderPlaceholder();

			rerender( placeholder( ORIGINAL_CONTENT, true ) );
			fireEvent.mouseUp( getOverlay( container ) );

			expect( getOverlay( container ) ).not.toBeInTheDocument();
		} );

		it( 'covers the player again once the block is deselected', () => {
			const { container, rerender } = renderPlaceholder();
			rerender( placeholder( ORIGINAL_CONTENT, true ) );
			fireEvent.mouseUp( getOverlay( container ) );

			rerender( placeholder( ORIGINAL_CONTENT, false ) );

			expect( getOverlay( container ) ).toBeInTheDocument();
		} );
	} );
} );

function renderPlaceholder( originalContent = ORIGINAL_CONTENT ) {
	return render( placeholder( originalContent, false ) );
}

function placeholder( originalContent, isSelected ) {
	return (
		<VideoPressUnsupported
			attributes={ {
				originalName: 'videopress/video',
				originalContent,
			} }
			isSelected={ isSelected }
		/>
	);
}

function getOverlay( container ) {
	return container.querySelector(
		'.gutenberg-kit-videopress-unsupported__overlay'
	);
}
