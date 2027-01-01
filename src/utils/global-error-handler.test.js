import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest';
import { setUpGlobalErrorHandlers } from './global-error-handler';
import { logException } from './bridge';
import { debug } from './logger';

vi.mock( './bridge' );
vi.mock( './logger' );

describe( 'setUpGlobalErrorHandlers', () => {
	beforeAll( () => {
		setUpGlobalErrorHandlers();
	} );

	beforeEach( () => {
		vi.clearAllMocks();
	} );

	it( 'reports unhandled errors', () => {
		const error = new Error( 'Boom' );
		error.stack = 'Error: Boom';

		dispatchErrorEvent( { message: 'Uncaught Error: Boom', error } );

		expect( logException ).toHaveBeenCalledWith(
			error,
			expect.objectContaining( {
				isHandled: false,
				handledBy: 'window.error',
			} )
		);
	} );

	it.each( [
		'ResizeObserver loop completed with undelivered notifications.',
		'ResizeObserver loop limit exceeded',
	] )( 'ignores the ResizeObserver loop error "%s"', ( message ) => {
		dispatchErrorEvent( { message, error: null } );

		expect( logException ).not.toHaveBeenCalled();
		expect( debug ).toHaveBeenCalledWith(
			expect.stringContaining( message )
		);
	} );

	it( 'reports thrown errors that mention a ResizeObserver loop', () => {
		const error = new Error( 'ResizeObserver loop limit exceeded' );
		error.stack = 'Error: ResizeObserver loop limit exceeded';

		dispatchErrorEvent( {
			message: 'Uncaught Error: ResizeObserver loop limit exceeded',
			error,
		} );

		expect( logException ).toHaveBeenCalledWith( error, expect.anything() );
	} );

	it( 'ignores sanitized cross-origin script errors', () => {
		dispatchErrorEvent( { message: 'Script error.', error: null } );

		expect( logException ).not.toHaveBeenCalled();
	} );

	describe( 'unhandled rejections', () => {
		it( 'reports Error reasons unchanged', () => {
			const error = new Error( 'Boom' );
			error.stack = 'Error: Boom';

			dispatchRejectionEvent( error );

			expect( logException ).toHaveBeenCalledWith( error, {
				context: {},
				tags: {},
				isHandled: false,
				handledBy: 'unhandledrejection',
			} );
		} );

		it( 'ignores Error reasons thrown by external scripts', () => {
			const error = new Error( 'Boom' );
			error.stack =
				'Error: Boom\n    at load (https://cdn.example.com/plugin.js:1:1)';

			dispatchRejectionEvent( error );

			expect( logException ).not.toHaveBeenCalled();
		} );

		it( 'reports codes that mention http', () => {
			const { error } = reportRejection( {
				code: 'http_request_failed',
			} );

			expect( error.message ).toBe(
				'Unhandled rejection: http_request_failed'
			);
		} );

		it( 'reports primitive reasons as their string value', () => {
			const { error, context } = reportRejection( 'Timed out' );

			expect( error.message ).toBe( 'Timed out' );
			expect( context ).toEqual( {} );
		} );

		it( 'titles object reasons by their code and keeps the message in context', () => {
			const { error, context } = reportRejection( {
				code: 'fetch_error',
				message: 'Could not get a valid response from the server.',
			} );

			expect( error.message ).toBe( 'Unhandled rejection: fetch_error' );
			expect( context ).toEqual( {
				reasonCode: 'fetch_error',
				reasonMessage:
					'Could not get a valid response from the server.',
				reasonType: 'Object',
				reasonKeys: 'code, message',
			} );
		} );

		it( 'reports the response status as a string', () => {
			const { context } = reportRejection( {
				code: 'invalid_json',
				data: { status: 502 },
			} );

			expect( context ).toEqual( {
				reasonCode: 'invalid_json',
				reasonStatus: '502',
				reasonType: 'Object',
				reasonKeys: 'code, data',
			} );
		} );

		it( 'titles object reasons without a code by their type', () => {
			const { error, context } = reportRejection( { foo: 1 } );

			expect( error.message ).toBe(
				'Unhandled rejection: Object without code'
			);
			expect( context ).toEqual( {
				reasonType: 'Object',
				reasonKeys: 'foo',
			} );
		} );

		it( 'reports Response reasons by type and status', () => {
			const { error, context } = reportRejection(
				new Response( null, { status: 500 } )
			);

			expect( error.message ).toBe(
				'Unhandled rejection: Response without code'
			);
			expect( context ).toEqual( {
				reasonType: 'Response',
				reasonStatus: '500',
				reasonKeys: '',
			} );
		} );

		it( 'truncates long messages', () => {
			const { context } = reportRejection( {
				code: 'x',
				message: 'a'.repeat( 300 ),
			} );

			expect( context.reasonMessage ).toBe( 'a'.repeat( 200 ) );
		} );

		it( 'caps the listed keys', () => {
			const { context } = reportRejection(
				Object.fromEntries(
					[ ...'abcdefghijkl' ].map( ( key ) => [ key, 1 ] )
				)
			);

			expect( context.reasonKeys ).toBe(
				'a, b, c, d, e, f, g, h, i, j, +2 more'
			);
		} );
	} );
} );

function dispatchErrorEvent( { message, error } ) {
	window.dispatchEvent(
		new ErrorEvent( 'error', { message, error, filename: '' } )
	);
}

function dispatchRejectionEvent( reason ) {
	const event = new Event( 'unhandledrejection' );
	event.reason = reason;
	window.dispatchEvent( event );
}

function reportRejection( reason ) {
	dispatchRejectionEvent( reason );
	const [ error, { context } ] = logException.mock.calls[ 0 ];
	return { error, context };
}
