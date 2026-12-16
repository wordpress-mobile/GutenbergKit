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
} );

function dispatchErrorEvent( { message, error } ) {
	window.dispatchEvent(
		new ErrorEvent( 'error', { message, error, filename: '' } )
	);
}
