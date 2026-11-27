import { describe, it, expect, beforeEach, vi } from 'vitest';
import { postActivityMiddleware } from './post-activity';
import * as bridge from './bridge';

vi.mock( './bridge', async ( importOriginal ) => {
	const actual = await importOriginal();
	return {
		...actual,
		getGBKit: vi.fn(),
		onPostRequestSent: vi.fn(),
		onPostRequestCompleted: vi.fn(),
		onPostRequestFailed: vi.fn(),
	};
} );

const post = {
	id: 42,
	type: 'post',
	restBase: 'posts',
	restNamespace: 'wp/v2',
};

function jsonResponse( status, body ) {
	return new Response( JSON.stringify( body ), {
		status,
		headers: { 'Content-Type': 'application/json' },
	} );
}

describe( 'postActivityMiddleware', () => {
	beforeEach( () => {
		vi.clearAllMocks();
		bridge.getGBKit.mockReturnValue( { post, reportsPostActivity: true } );
	} );

	it( 'reports a save and its response, and returns the parsed body', async () => {
		const next = vi
			.fn()
			.mockResolvedValue( jsonResponse( 200, { id: 42 } ) );

		const result = await postActivityMiddleware(
			{
				method: 'PUT',
				path: '/wp/v2/posts/42',
				data: { title: 'Saved' },
			},
			next
		);

		expect( result ).toEqual( { id: 42 } );
		expect( next ).toHaveBeenCalledWith(
			expect.objectContaining( { parse: false } )
		);
		const sent = bridge.onPostRequestSent.mock.calls[ 0 ][ 0 ];
		expect( sent ).toMatchObject( {
			method: 'PUT',
			path: '/wp/v2/posts/42',
			body: '{"title":"Saved"}',
		} );
		expect( bridge.onPostRequestCompleted ).toHaveBeenCalledWith(
			expect.objectContaining( {
				requestId: sent.requestId,
				status: 200,
				body: '{"id":42}',
			} )
		);
	} );

	it( 'reports an error response and rejects as apiFetch does', async () => {
		const error = { code: 'rest_forbidden', message: 'No.' };
		const next = vi.fn().mockRejectedValue( jsonResponse( 403, error ) );

		await expect(
			postActivityMiddleware(
				{ method: 'PUT', path: '/wp/v2/posts/42' },
				next
			)
		).rejects.toEqual( error );
		expect( bridge.onPostRequestCompleted ).toHaveBeenCalledWith(
			expect.objectContaining( { status: 403 } )
		);
	} );

	it( 'reports a request that got no response', async () => {
		const offline = new TypeError( 'Failed to fetch' );
		const next = vi.fn().mockRejectedValue( offline );

		await expect(
			postActivityMiddleware(
				{ path: '/wp/v2/posts/42?context=edit' },
				next
			)
		).rejects.toBe( offline );
		expect( bridge.onPostRequestFailed ).toHaveBeenCalledWith(
			expect.objectContaining( { reason: 'Failed to fetch' } )
		);
		expect( bridge.onPostRequestCompleted ).not.toHaveBeenCalled();
	} );

	it( 'leaves other requests, and every request without the opt-in, alone', async () => {
		const next = vi.fn().mockResolvedValue( { id: 7 } );

		await postActivityMiddleware( { path: '/wp/v2/categories' }, next );
		bridge.getGBKit.mockReturnValue( { post } );
		await postActivityMiddleware(
			{ method: 'PUT', path: '/wp/v2/posts/42' },
			next
		);

		expect( bridge.onPostRequestSent ).not.toHaveBeenCalled();
		expect( next ).not.toHaveBeenCalledWith(
			expect.objectContaining( { parse: false } )
		);
	} );

	it( 'reports a create for a post that is not on the server yet', async () => {
		bridge.getGBKit.mockReturnValue( {
			post: { ...post, id: -1 },
			reportsPostActivity: true,
		} );
		const next = vi
			.fn()
			.mockResolvedValue( jsonResponse( 201, { id: 77 } ) );

		await postActivityMiddleware(
			{ method: 'POST', path: '/wp/v2/posts', data: { title: 'New' } },
			next
		);

		expect( bridge.onPostRequestSent ).toHaveBeenCalledWith(
			expect.objectContaining( { method: 'POST', path: '/wp/v2/posts' } )
		);
	} );
} );
