import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook } from '@testing-library/react';
import { getBlockType, parse, serialize } from '@wordpress/blocks';
import { useHostBridge } from '../use-host-bridge';

const mockGetEditedPostAttribute = vi.fn();
const mockGetEditedPostContent = vi.fn();
const mockGetEntityRecordEdits = vi.fn();
const mockGetSelectedBlockClientId = vi.fn();
const mockGetBlock = vi.fn();
const mockGetSelectionStart = vi.fn();
const mockGetSelectionEnd = vi.fn();
const mockUpdateBlock = vi.fn();
const mockSelectionChange = vi.fn();

vi.mock( '@wordpress/data', () => ( {
	useSelect: ( store ) => {
		if ( store?.name === 'core/editor' ) {
			return {
				getEditedPostAttribute: mockGetEditedPostAttribute,
				getEditedPostContent: mockGetEditedPostContent,
			};
		}
		if ( store?.name === 'core' ) {
			return { getEntityRecordEdits: mockGetEntityRecordEdits };
		}
		// block-editor store selectors
		return {
			getSelectedBlockClientId: mockGetSelectedBlockClientId,
			getBlock: mockGetBlock,
			getSelectionStart: mockGetSelectionStart,
			getSelectionEnd: mockGetSelectionEnd,
		};
	},
	useDispatch: () => ( {
		editEntityRecord: vi.fn(),
		undo: vi.fn(),
		redo: vi.fn(),
		switchEditorMode: vi.fn(),
		updateBlock: mockUpdateBlock,
		selectionChange: mockSelectionChange,
	} ),
} ) );
vi.mock( '@wordpress/core-data', () => ( { store: { name: 'core' } } ) );
vi.mock( '@wordpress/editor' );
vi.mock( '@wordpress/blocks' );
vi.mock( '@wordpress/rich-text', () => ( {
	create: vi.fn( ( { html } ) => ( {
		text: html,
		formats: [],
		replacements: [],
		start: 0,
		end: html.length,
	} ) ),
	insert: vi.fn( ( value, text ) => ( {
		text: value.text + text,
		formats: [],
		replacements: [],
		start: 0,
		end: value.text.length + text.length,
	} ) ),
	toHTMLString: vi.fn( ( { value } ) => value.text ),
} ) );
vi.mock( '@wordpress/block-editor' );

const defaultPost = {
	id: 1,
	type: 'post',
	title: { raw: '' },
	content: { raw: '' },
};

describe( 'useHostBridge', () => {
	let editorRef;
	let markBridgeReady;

	beforeEach( () => {
		vi.clearAllMocks();
		// Default to a new persistent edit on every read, so tests that only
		// vary the content exercise the markup comparison.
		mockGetEntityRecordEdits.mockImplementation( () => ( {
			content: () => {},
		} ) );
		editorRef = { current: document.createElement( 'div' ) };
		markBridgeReady = vi.fn();
		// Reset window.editor to initial state (matches the module-level
		// `window.editor = window.editor || {}` in use-host-bridge.js)
		window.editor = {};
	} );

	it( 'assigns window.editor methods and calls markBridgeReady', () => {
		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		// Verify all bridge methods exist
		expect( window.editor.setContent ).toBeTypeOf( 'function' );
		expect( window.editor.setTitle ).toBeTypeOf( 'function' );
		expect( window.editor.getContent ).toBeTypeOf( 'function' );
		expect( window.editor.getTitleAndContent ).toBeTypeOf( 'function' );
		expect( window.editor.undo ).toBeTypeOf( 'function' );
		expect( window.editor.redo ).toBeTypeOf( 'function' );
		expect( window.editor.switchEditorMode ).toBeTypeOf( 'function' );
		expect( window.editor.dismissTopModal ).toBeTypeOf( 'function' );
		expect( window.editor.focus ).toBeTypeOf( 'function' );
		expect( window.editor.appendTextAtCursor ).toBeTypeOf( 'function' );

		expect( markBridgeReady ).toHaveBeenCalledTimes( 1 );
	} );

	it( 'getTitleAndContent returns plain strings when data store returns objects', () => {
		mockGetEditedPostAttribute.mockReturnValue( {
			raw: 'Hello World',
			rendered: '<b>Hello World</b>',
		} );
		mockGetEditedPostContent.mockReturnValue( {
			raw: '<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->',
			rendered: '<p>Hello</p>',
			protected: false,
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( 'Hello World' );
		expect( result.content ).toBe(
			'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->'
		);
	} );

	it( 'getTitleAndContent passes through plain strings unchanged', () => {
		mockGetEditedPostAttribute.mockReturnValue( 'Plain Title' );
		mockGetEditedPostContent.mockReturnValue( 'Plain Content' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( 'Plain Title' );
		expect( result.content ).toBe( 'Plain Content' );
	} );

	it( 'getContent returns normalized content string', () => {
		mockGetEditedPostAttribute.mockReturnValue( 'Title' );
		mockGetEditedPostContent.mockReturnValue( {
			raw: '<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->',
			rendered: '<p>Hello</p>',
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getContent();
		expect( typeof result ).toBe( 'string' );
		expect( result ).toBe(
			'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->'
		);
	} );

	it( 'getTitleAndContent returns empty strings when data store returns null', () => {
		mockGetEditedPostAttribute.mockReturnValue( null );
		mockGetEditedPostContent.mockReturnValue( null );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( '' );
		expect( result.content ).toBe( '' );
	} );

	it( 'getTitleAndContent returns empty strings when data store returns undefined', () => {
		mockGetEditedPostAttribute.mockReturnValue( undefined );
		mockGetEditedPostContent.mockReturnValue( undefined );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( '' );
		expect( result.content ).toBe( '' );
	} );

	it( 'getTitleAndContent returns empty string for object with raw: null', () => {
		mockGetEditedPostAttribute.mockReturnValue( { raw: null } );
		mockGetEditedPostContent.mockReturnValue( {
			raw: undefined,
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( '' );
		expect( result.content ).toBe( '' );
	} );

	it( 'getTitleAndContent returns empty string for arrays', () => {
		mockGetEditedPostAttribute.mockReturnValue( [ 'unexpected' ] );
		mockGetEditedPostContent.mockReturnValue( [] );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( '' );
		expect( result.content ).toBe( '' );
	} );

	it( 'getTitleAndContent coerces non-string primitives to strings', () => {
		mockGetEditedPostAttribute.mockReturnValue( 42 );
		mockGetEditedPostContent.mockReturnValue( false );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.title ).toBe( '42' );
		expect( result.content ).toBe( 'false' );
	} );

	it( 'getTitleAndContent reports changed correctly with object values', () => {
		mockGetEditedPostAttribute.mockReturnValue( {
			raw: 'Changed Title',
			rendered: '<b>Changed Title</b>',
		} );
		mockGetEditedPostContent.mockReturnValue( '' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const first = window.editor.getTitleAndContent();
		expect( first.changed ).toBe( true );
		expect( first.title ).toBe( 'Changed Title' );

		const second = window.editor.getTitleAndContent();
		expect( second.changed ).toBe( false );
	} );

	it( 'getTitleAndContent reports changed: false when values match initial state', () => {
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValue( '' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result.changed ).toBe( false );
	} );

	it( 'getTitleAndContent reports changed: false for an untouched template', () => {
		const template =
			'<!-- wp:heading -->\n<h2>From the template</h2>\n<!-- /wp:heading -->';
		parse.mockImplementationOnce( ( content ) => content );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValue( template );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.getTitleAndContent();
		expect( result ).toEqual( {
			title: '',
			content: template,
			changed: false,
		} );
	} );

	it( 'getTitleAndContent ignores blocks migrated while parsing', () => {
		// The baseline serializes the migrated blocks, but without an edit
		// the editor still returns the stored markup.
		parse.mockImplementationOnce( () => 'Migrated' );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEntityRecordEdits.mockReturnValue( {} );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValue( 'Stored' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		expect( window.editor.getTitleAndContent() ).toEqual( {
			title: '',
			content: 'Stored',
			changed: false,
		} );
	} );

	it( 'getTitleAndContent ignores non-persistent changes', () => {
		parse.mockImplementationOnce( ( value ) => value );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEntityRecordEdits.mockReturnValue( { content: () => {} } );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValueOnce( 'Original' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		// A block wrote an attribute on mount without replacing the edit.
		mockGetEditedPostContent.mockReturnValue( 'Original with cache' );

		expect( window.editor.getTitleAndContent().changed ).toBe( false );
	} );

	it( 'getTitleAndContent reports a persistent change after non-persistent ones', () => {
		parse.mockImplementationOnce( ( value ) => value );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEntityRecordEdits.mockReturnValue( {} );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValueOnce( 'Original' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		mockGetEditedPostContent.mockReturnValue( 'Original with cache' );
		expect( window.editor.getTitleAndContent().changed ).toBe( false );

		mockGetEntityRecordEdits.mockReturnValue( { content: () => {} } );
		mockGetEditedPostContent.mockReturnValue( 'Edited with cache' );
		expect( window.editor.getTitleAndContent() ).toEqual( {
			title: '',
			content: 'Edited with cache',
			changed: true,
		} );

		// The baseline advanced, so the same state reports no further change.
		expect( window.editor.getTitleAndContent().changed ).toBe( false );
	} );

	it( 'getTitleAndContent reports no change when an edit restores the baseline', () => {
		parse.mockImplementationOnce( ( value ) => value );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValue( 'Original' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		// The default mock reports an edit, but the markup matches the baseline.
		expect( window.editor.getTitleAndContent().changed ).toBe( false );
	} );

	it( 'getTitleAndContent reports typing that continues after a read', () => {
		parse.mockImplementationOnce( ( value ) => value );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEntityRecordEdits.mockReturnValue( {} );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValueOnce( 'Hello' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		// Core keeps one edit for a run of typing in the same field.
		mockGetEntityRecordEdits.mockReturnValue( { content: () => {} } );
		mockGetEditedPostContent.mockReturnValue( 'Hello wo' );
		expect( window.editor.getTitleAndContent().changed ).toBe( true );

		mockGetEditedPostContent.mockReturnValue( 'Hello world' );
		expect( window.editor.getTitleAndContent() ).toEqual( {
			title: '',
			content: 'Hello world',
			changed: true,
		} );
	} );

	it( 'getTitleAndContent reports undoing to the opened content after a read', () => {
		parse.mockImplementationOnce( () => 'Migrated' );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEntityRecordEdits.mockReturnValue( {} );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValueOnce( 'Stored' );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		mockGetEntityRecordEdits.mockReturnValue( { content: () => {} } );
		mockGetEditedPostContent.mockReturnValue( 'Edited' );
		expect( window.editor.getTitleAndContent().changed ).toBe( true );

		// Undo removes the edit, so the host must get the opened content back.
		mockGetEntityRecordEdits.mockReturnValue( {} );
		mockGetEditedPostContent.mockReturnValue( 'Stored' );
		expect( window.editor.getTitleAndContent() ).toEqual( {
			title: '',
			content: 'Stored',
			changed: true,
		} );
	} );

	it( "getTitleAndContent starts from the host's content when the editor has none", () => {
		const content =
			'<!-- wp:paragraph -->\n<p>Host</p>\n<!-- /wp:paragraph -->';
		parse.mockImplementationOnce( ( value ) => value );
		serialize.mockImplementationOnce( ( blocks ) => blocks );
		mockGetEditedPostAttribute.mockReturnValue( '' );
		mockGetEditedPostContent.mockReturnValueOnce( '' );
		mockGetEditedPostContent.mockReturnValue( content );

		renderHook( () =>
			useHostBridge(
				{ ...defaultPost, content: { raw: content } },
				editorRef,
				markBridgeReady
			)
		);

		const result = window.editor.getTitleAndContent();
		expect( result.changed ).toBe( false );
	} );

	it( 'appendTextAtCursor normalizes object-shaped block content', () => {
		mockGetSelectedBlockClientId.mockReturnValue( 'block-1' );
		mockGetBlock.mockReturnValue( {
			name: 'core/paragraph',
			clientId: 'block-1',
			attributes: {
				content: {
					raw: '<p>Existing</p>',
					rendered: '<p>Existing</p>',
				},
			},
		} );
		getBlockType.mockReturnValue( {
			attributes: { content: { type: 'string' } },
		} );
		mockGetSelectionStart.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: 8,
		} );
		mockGetSelectionEnd.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: 8,
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.appendTextAtCursor( ' appended' );

		expect( result ).toBe( true );
		expect( mockUpdateBlock ).toHaveBeenCalledWith( 'block-1', {
			attributes: expect.objectContaining( {
				content: expect.any( String ),
			} ),
		} );
	} );

	it( 'appendTextAtCursor works with plain string block content', () => {
		mockGetSelectedBlockClientId.mockReturnValue( 'block-1' );
		mockGetBlock.mockReturnValue( {
			name: 'core/paragraph',
			clientId: 'block-1',
			attributes: { content: 'Hello' },
		} );
		getBlockType.mockReturnValue( {
			attributes: { content: { type: 'string' } },
		} );
		mockGetSelectionStart.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: 5,
		} );
		mockGetSelectionEnd.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: 5,
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		const result = window.editor.appendTextAtCursor( ' World' );

		expect( result ).toBe( true );
		expect( mockUpdateBlock ).toHaveBeenCalledWith( 'block-1', {
			attributes: expect.objectContaining( {
				content: expect.any( String ),
			} ),
		} );
	} );

	it( 'appendTextAtCursor preserves existing content when block attribute is a RichTextData object', () => {
		const existingContent = 'Existing block content @';
		const richTextData = {
			toString: () => existingContent,
			valueOf: () => existingContent,
			toHTMLString: () => existingContent,
		};

		mockGetSelectedBlockClientId.mockReturnValue( 'block-1' );
		mockGetBlock.mockReturnValue( {
			name: 'core/paragraph',
			clientId: 'block-1',
			attributes: { content: richTextData },
		} );
		getBlockType.mockReturnValue( {
			attributes: { content: { type: 'string' } },
		} );
		mockGetSelectionStart.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: existingContent.length,
		} );
		mockGetSelectionEnd.mockReturnValue( {
			clientId: 'block-1',
			attributeKey: 'content',
			offset: existingContent.length,
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		window.editor.appendTextAtCursor( 'username ' );

		// The block should contain the original content plus the
		// appended text — not just the appended text alone.
		expect( mockUpdateBlock ).toHaveBeenCalledWith( 'block-1', {
			attributes: expect.objectContaining( {
				content: 'Existing block content @username ',
			} ),
		} );
	} );

	it( 'appendTextAtCursor returns false when no block is selected', () => {
		mockGetSelectedBlockClientId.mockReturnValue( null );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		expect( window.editor.appendTextAtCursor( 'text' ) ).toBe( false );
	} );

	it( 'appendTextAtCursor returns false for blocks without content attribute', () => {
		mockGetSelectedBlockClientId.mockReturnValue( 'block-1' );
		mockGetBlock.mockReturnValue( {
			name: 'core/image',
			clientId: 'block-1',
			attributes: { url: 'test.jpg' },
		} );
		getBlockType.mockReturnValue( {
			attributes: { url: { type: 'string' } },
		} );

		renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		expect( window.editor.appendTextAtCursor( 'text' ) ).toBe( false );
	} );

	it( 'cleans up window.editor methods on unmount', () => {
		const { unmount } = renderHook( () =>
			useHostBridge( defaultPost, editorRef, markBridgeReady )
		);

		expect( window.editor.setContent ).toBeTypeOf( 'function' );

		unmount();

		expect( window.editor.setContent ).toBeUndefined();
		expect( window.editor.setTitle ).toBeUndefined();
		expect( window.editor.getContent ).toBeUndefined();
		expect( window.editor.getTitleAndContent ).toBeUndefined();
		expect( window.editor.undo ).toBeUndefined();
		expect( window.editor.redo ).toBeUndefined();
		expect( window.editor.switchEditorMode ).toBeUndefined();
		expect( window.editor.dismissTopModal ).toBeUndefined();
		expect( window.editor.focus ).toBeUndefined();
		expect( window.editor.appendTextAtCursor ).toBeUndefined();
	} );
} );
