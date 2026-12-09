#!/usr/bin/env node

/**
 * Fail when a translatable string in the editor's source is not one of
 * Gutenberg's strings.
 *
 * The editor loads only Gutenberg's translations, so a string without a text
 * domain is translated only while Gutenberg has the exact same string. When
 * Gutenberg rewords one, the editor's copy silently renders in English; this
 * check surfaces that. Strings in other text domains are not looked up in these
 * bundles, so they are skipped.
 *
 * Every bundle lists all of Gutenberg's strings, translated or not, so a match
 * confirms the string is in Gutenberg's translation project rather than that a
 * locale has translated it yet.
 */
import { readdirSync, readFileSync } from 'fs';
import { dirname, join, relative } from 'path';
import { fileURLToPath } from 'url';
import { parseSync, Visitor } from 'vite';
import { error, info } from '../src/utils/logger.js';

const rootDir = join( dirname( fileURLToPath( import.meta.url ) ), '..' );
const sourceDir = join( rootDir, 'src' );
const translationsDir = join( sourceDir, 'translations' );

/**
 * Argument positions of each `@wordpress/i18n` function.
 */
const I18N_FUNCTIONS = {
	__: { msgid: 0, domain: 1 },
	_x: { msgid: 0, context: 1, domain: 2 },
	_n: { msgid: 0, domain: 3 },
	_nx: { msgid: 0, context: 3, domain: 4 },
};

// The separator gettext places between a string's context and its msgid.
const CONTEXT_SEPARATOR = '\u0004';

process.exitCode = checkTranslationStrings();

/**
 * Reports the default-domain strings that are not Gutenberg's.
 *
 * @return {number} The process exit code.
 */
function checkTranslationStrings() {
	const gutenbergKeys = loadGutenbergKeys();
	if ( gutenbergKeys.size === 0 ) {
		error(
			'No translation bundles found in src/translations. Run `make fetch-translations` first.'
		);
		return 1;
	}

	const strings = findSourceFiles( sourceDir )
		.flatMap( extractStrings )
		.filter( ( string ) => string.unreadable || string.isDefaultDomain );
	const problems = strings.filter(
		( string ) => string.unreadable || ! gutenbergKeys.has( string.key )
	);

	if ( problems.length === 0 ) {
		info(
			`All ${ strings.length } translatable strings without a text domain match Gutenberg strings.`
		);
		return 0;
	}

	error(
		`${ problems.length } translatable string(s) do not match a Gutenberg string:`
	);
	for ( const { location, key, unreadable } of problems ) {
		error(
			unreadable
				? `  ${ location }: arguments must be string literals to be checked`
				: `  ${ location }: ${ JSON.stringify( key ) }`
		);
	}
	error(
		'Match the wording of an existing Gutenberg string, or move the string to a text domain the editor translates.'
	);
	return 1;
}

/**
 * Collects the keys of Gutenberg's strings from the fetched bundles.
 *
 * @return {Set<string>} Keys, each a msgid optionally prefixed by its context.
 */
function loadGutenbergKeys() {
	const keys = new Set();
	let bundleNames = [];
	try {
		bundleNames = readdirSync( translationsDir ).filter( ( name ) =>
			name.endsWith( '.json' )
		);
	} catch {
		return keys;
	}

	for ( const name of bundleNames ) {
		const bundle = JSON.parse(
			readFileSync( join( translationsDir, name ), 'utf8' )
		);
		for ( const key of Object.keys( bundle ) ) {
			keys.add( key );
		}
	}
	return keys;
}

/**
 * Lists the editor's JavaScript source files, excluding tests and bundles.
 *
 * @param {string} dir The directory to search.
 *
 * @return {string[]} Absolute file paths.
 */
function findSourceFiles( dir ) {
	return readdirSync( dir, { recursive: true } )
		.filter(
			( path ) =>
				/\.jsx?$/.test( path ) &&
				! /\.test\.jsx?$/.test( path ) &&
				! join( dir, path ).startsWith( translationsDir )
		)
		.map( ( path ) => join( dir, path ) );
}

/**
 * Extracts every `@wordpress/i18n` call in a file.
 *
 * @param {string} file Absolute path of the file to parse.
 *
 * @return {Array<Object>} One entry per call: its location, its translation key,
 * whether it uses the default text domain, and whether its arguments could not
 * be read.
 */
function extractStrings( file ) {
	const source = readFileSync( file, 'utf8' );
	const { program, errors } = parseSync( file, source );
	if ( errors.length > 0 ) {
		throw new Error(
			`Failed to parse ${ file }: ${ errors[ 0 ].message }`
		);
	}

	const strings = [];
	new Visitor( {
		CallExpression( node ) {
			if (
				node.callee.type !== 'Identifier' ||
				! Object.hasOwn( I18N_FUNCTIONS, node.callee.name )
			) {
				return;
			}
			const positions = I18N_FUNCTIONS[ node.callee.name ];

			const read = ( index ) =>
				index === undefined
					? undefined
					: readStringLiteral( node.arguments[ index ] );
			const msgid = read( positions.msgid );
			const context = read( positions.context );
			const domain = read( positions.domain );
			const location = `${ relative( rootDir, file ) }:${ lineOf(
				source,
				node.start
			) }`;

			strings.push( {
				location,
				key: context
					? `${ context }${ CONTEXT_SEPARATOR }${ msgid }`
					: msgid,
				isDefaultDomain: domain === undefined || domain === 'default',
				unreadable:
					msgid === null || context === null || domain === null,
			} );
		},
	} ).visit( program );
	return strings;
}

/**
 * Reads a string literal argument.
 *
 * @param {Object|undefined} node The argument node.
 *
 * @return {string|null|undefined} The string, `undefined` when the argument is
 * absent, or `null` when it is not a string literal.
 */
function readStringLiteral( node ) {
	if ( ! node ) {
		return undefined;
	}
	if ( node.type === 'Literal' && typeof node.value === 'string' ) {
		return node.value;
	}
	if ( node.type === 'TemplateLiteral' && node.expressions.length === 0 ) {
		return node.quasis[ 0 ].value.cooked;
	}
	return null;
}

/**
 * Converts a character offset into a one-based line number.
 *
 * @param {string} source The file contents.
 * @param {number} offset The character offset.
 *
 * @return {number} The line number.
 */
function lineOf( source, offset ) {
	return source.slice( 0, offset ).split( '\n' ).length;
}
