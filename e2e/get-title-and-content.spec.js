import { test, expect } from '@playwright/test';
import EditorPage from './editor-page';

// Core migrates these legacy alignment attributes when parsing, so the
// serialized blocks differ from the stored markup.
const MIGRATED_CONTENT = [
	'<!-- wp:heading {"textAlign":"center"} -->',
	'<h2 class="wp-block-heading has-text-align-center">Centered heading</h2>',
	'<!-- /wp:heading -->',
	'',
	'<!-- wp:paragraph {"align":"center"} -->',
	'<p class="has-text-align-center">Centered paragraph</p>',
	'<!-- /wp:paragraph -->',
].join( '\n' );

test.describe( 'getTitleAndContent', () => {
	test( 'returns correct title and content before any edits', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: 'Initial Title',
				content:
					'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->',
			},
		} );

		const result = await editor.getTitleAndContent();

		expect( typeof result.title ).toBe( 'string' );
		expect( typeof result.content ).toBe( 'string' );
		expect( result.title ).toBe( 'Initial Title' );
		expect( result.content ).toBe(
			'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->'
		);
		expect( result.changed ).toBe( false );
	} );

	test( 'reports no change for untouched blocks migrated on parse', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content: MIGRATED_CONTENT,
			},
		} );

		const result = await editor.getTitleAndContent();

		expect( result.content ).toBe( MIGRATED_CONTENT );
		expect( result.changed ).toBe( false );
	} );

	test( 'reports no change for edits that cancel out on migrated blocks', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content: MIGRATED_CONTENT,
			},
		} );

		await page.getByText( 'Centered paragraph' ).click();
		await page.keyboard.press( 'End' );
		await page.keyboard.type( 'x' );
		await page.keyboard.press( 'Backspace' );

		const isDirty = await page.evaluate( () =>
			window.wp.data.select( 'core/editor' ).isEditedPostDirty()
		);
		const result = await editor.getTitleAndContent();

		// The edits are real and the content is now the migrated markup, so
		// only a serialized baseline recognizes it as unchanged.
		expect( isDirty ).toBe( true );
		expect( result.content ).not.toBe( MIGRATED_CONTENT );
		expect( result.changed ).toBe( false );
	} );

	test( 'reports no change for non-persistent block updates', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content:
					'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->',
			},
		} );

		// Mirrors blocks that cache derived attributes on mount.
		await page.evaluate( () => {
			const blockEditor = window.wp.data.dispatch( 'core/block-editor' );
			const [ clientId ] = window.wp.data
				.select( 'core/block-editor' )
				.getBlockOrder();
			blockEditor.__unstableMarkNextChangeAsNotPersistent();
			blockEditor.updateBlockAttributes( clientId, {
				className: 'is-cached',
			} );
		} );

		const untouched = await editor.getTitleAndContent();
		expect( untouched.content ).toContain( 'is-cached' );
		expect( untouched.changed ).toBe( false );

		await page
			.getByRole( 'document', { name: /Block: Paragraph/ } )
			.click();
		await page.keyboard.press( 'End' );
		await page.keyboard.type( ' world' );

		const edited = await editor.getTitleAndContent();
		expect( edited.content ).toContain( 'Hello world' );
		expect( edited.changed ).toBe( true );
	} );

	test( 'reports typing that continues after a read', async ( { page } ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content:
					'<!-- wp:paragraph -->\n<p>Hello</p>\n<!-- /wp:paragraph -->',
			},
		} );
		const isSameContentEdit = () =>
			page.evaluate( () => {
				const edit = window.wp.data
					.select( 'core' )
					.getEntityRecordEdits( 'postType', 'post', 1 )?.content;
				const same = edit === window.__lastContentEdit;
				window.__lastContentEdit = edit;
				return same;
			} );

		await page
			.getByRole( 'document', { name: /Block: Paragraph/ } )
			.click();
		await page.keyboard.press( 'End' );
		await page.keyboard.type( ' wo' );
		await isSameContentEdit();
		const first = await editor.getTitleAndContent();
		await page.keyboard.type( 'rld' );
		const second = await editor.getTitleAndContent();

		// Core keeps one edit for a run of typing in the same field.
		expect(
			await isSameContentEdit(),
			'Precondition: core no longer keeps one edit for a run of typing, so revisit this test rather than the bridge'
		).toBe( true );
		expect( first.changed ).toBe( true );
		expect( second.content ).toContain( 'Hello world' );
		expect( second.changed ).toBe( true );
	} );

	test( 'reports undoing to the opened content after a read', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content: MIGRATED_CONTENT,
			},
		} );

		await page.getByText( 'Centered paragraph' ).click();
		await page.keyboard.press( 'End' );
		await page.keyboard.type( 'x' );
		const edited = await editor.getTitleAndContent();
		await page.evaluate( () => window.editor.undo() );
		const undone = await editor.getTitleAndContent();

		// The host holds the edit, so it must get the opened content back.
		expect( edited.changed ).toBe( true );
		expect( undone.content ).toBe( MIGRATED_CONTENT );
		expect( undone.changed ).toBe( true );
	} );

	test( 'reports no change for undoing to the opened content without a read', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: '',
				content: MIGRATED_CONTENT,
			},
		} );

		await page.getByText( 'Centered paragraph' ).click();
		await page.keyboard.press( 'End' );
		await page.keyboard.type( 'x' );
		await page.evaluate( () => window.editor.undo() );
		const result = await editor.getTitleAndContent();

		expect( result.content ).toBe( MIGRATED_CONTENT );
		expect( result.changed ).toBe( false );
	} );

	test( 'returns plain strings after editing the title', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: 'Original',
				content: '',
			},
		} );

		const titleInput = page.getByRole( 'textbox', {
			name: 'Add title',
		} );
		await titleInput.click();
		await page.keyboard.press( 'ControlOrMeta+a' );
		await page.keyboard.type( 'Updated Title' );

		const result = await editor.getTitleAndContent();

		expect( typeof result.title ).toBe( 'string' );
		expect( result.title ).toBe( 'Updated Title' );
		expect( result.changed ).toBe( true );
	} );

	test( 'returns plain strings after editing content', async ( { page } ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: 'Title',
				content: '',
			},
		} );

		await editor.clickBlockAppender();
		await page.keyboard.type( 'New paragraph' );

		const result = await editor.getTitleAndContent();

		expect( typeof result.title ).toBe( 'string' );
		expect( typeof result.content ).toBe( 'string' );
		expect( result.title ).toBe( 'Title' );
		expect( result.content ).toContain( 'New paragraph' );
		expect( result.changed ).toBe( true );
	} );

	test( 'returns plain strings with empty initial state', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup();

		const result = await editor.getTitleAndContent();

		expect( typeof result.title ).toBe( 'string' );
		expect( typeof result.content ).toBe( 'string' );
		expect( result.title ).toBe( '' );
		expect( result.content ).toBe( '' );
		expect( result.changed ).toBe( false );
	} );

	test( 'returns plain strings when data store title is a {raw, rendered} object', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: 'Initial Title',
				content: '',
			},
		} );

		// Inject an object-shaped title edit via editEntityRecord.
		// This simulates the Gutenberg data store bug where
		// getEditedPostAttribute bypasses getPostRawValue normalization
		// for values in the edits layer.
		await page.evaluate( () => {
			window.wp.data
				.dispatch( 'core' )
				.editEntityRecord( 'postType', 'post', 1, {
					title: {
						raw: 'Object Title',
						rendered: '<b>Object Title</b>',
					},
				} );
		} );

		const result = await editor.getTitleAndContent();

		expect( typeof result.title ).toBe( 'string' );
		expect( result.title ).toBe( 'Object Title' );
		expect( result.changed ).toBe( true );

		// Second call should report no further changes.
		const second = await editor.getTitleAndContent();
		expect( second.changed ).toBe( false );
	} );

	test( 'returns plain strings when data store content is a {raw, rendered} object', async ( {
		page,
	} ) => {
		const editor = new EditorPage( page );
		await editor.setup( {
			post: {
				id: 1,
				type: 'post',
				status: 'draft',
				title: 'Title',
				content: '',
			},
		} );

		await page.evaluate( () => {
			window.wp.data
				.dispatch( 'core' )
				.editEntityRecord( 'postType', 'post', 1, {
					content: {
						raw: '<!-- wp:paragraph --><p>Test</p><!-- /wp:paragraph -->',
						rendered: '<p>Test</p>',
					},
				} );
		} );

		const result = await editor.getTitleAndContent();

		expect( typeof result.content ).toBe( 'string' );
		expect( result.content ).toContain(
			'<!-- wp:paragraph --><p>Test</p><!-- /wp:paragraph -->'
		);
		expect( result.changed ).toBe( true );

		// Second call should report no further changes.
		const second = await editor.getTitleAndContent();
		expect( second.changed ).toBe( false );
	} );
} );
