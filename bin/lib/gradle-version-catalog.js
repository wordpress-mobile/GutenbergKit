/**
 * Reads Gradle version catalogs (`libs.versions.toml`) and compares versions
 * the way Gradle orders them. Handles the subset of TOML that catalogs use, so
 * this repository and WordPress-Android can be compared without a TOML
 * dependency.
 */

// Gradle ranks these qualifiers below a release; any other word ranks between
// `rc` and `snapshot`. `final`, `ga`, and `release` equal no qualifier.
const QUALIFIER_RANKS = {
	dev: 0,
	alpha: 1,
	a: 1,
	beta: 2,
	b: 2,
	milestone: 3,
	m: 3,
	rc: 4,
	cr: 4,
	snapshot: 6,
};
const OTHER_QUALIFIER_RANK = 5;
const RELEASE_QUALIFIERS = new Set( [ 'final', 'ga', 'release' ] );

/**
 * Parse a catalog's `[versions]` and `[libraries]` sections.
 *
 * Each library is keyed by its `group:name` coordinate, since catalog keys
 * differ between repositories. A library declared without a version, such as
 * one a BOM manages, maps to `null`. A `version.ref` naming a missing version
 * is listed in `unresolved` rather than guessed. `refs` maps each library that
 * uses a `version.ref` to that `[versions]` key.
 *
 * @param {string} toml Catalog contents.
 * @return {{versions: Map<string, string>, libraries: Map<string, string|null>, refs: Map<string, string>, unresolved: Array<{coordinate: string, ref: string}>}} Parsed catalog.
 */
export function parseVersionCatalog( toml ) {
	const sections = splitSections( toml );
	const versions = new Map();
	const libraries = new Map();
	const refs = new Map();
	const unresolved = [];

	for ( const [ key, value ] of sections.get( 'versions' ) ?? [] ) {
		const version = readVersionValue( value );
		if ( version !== undefined ) {
			versions.set( key, version );
		}
	}

	for ( const [ , value ] of sections.get( 'libraries' ) ?? [] ) {
		const library = readLibrary( value );
		if ( ! library ) {
			continue;
		}
		if ( library.ref === undefined ) {
			libraries.set( library.coordinate, library.version ?? null );
		} else if ( versions.has( library.ref ) ) {
			libraries.set( library.coordinate, versions.get( library.ref ) );
			refs.set( library.coordinate, library.ref );
		} else {
			unresolved.push( {
				coordinate: library.coordinate,
				ref: library.ref,
			} );
		}
	}

	return { versions, libraries, refs, unresolved };
}

/**
 * Replace a plain version under `[versions]`, keeping the line's quoting and any
 * trailing comment.
 *
 * @param {string} toml    Catalog contents.
 * @param {string} key     Key under `[versions]`.
 * @param {string} version The new version.
 * @return {string} The updated catalog.
 */
export function setCatalogVersion( toml, key, version ) {
	const lines = toml.split( '\n' );
	let inVersions = false;

	for ( let i = 0; i < lines.length; i++ ) {
		const trimmed = lines[ i ].trim();
		if ( trimmed.startsWith( '[' ) ) {
			inVersions = trimmed === '[versions]';
			continue;
		}
		if ( ! inVersions ) {
			continue;
		}
		const match = lines[ i ].match(
			/^(\s*(['"]?)([\w.-]+)\2\s*=\s*)(["'])[^"']*\4(.*)$/
		);
		if ( match?.[ 3 ] === key ) {
			const [ , prefix, , , quote, rest ] = match;
			lines[ i ] = `${ prefix }${ quote }${ version }${ quote }${ rest }`;
			return lines.join( '\n' );
		}
	}
	throw new Error( `No plain '${ key }' version under [versions].` );
}

/**
 * Compare two versions using Gradle's ordering: numeric parts numerically,
 * qualifiers such as `alpha` and `rc` below a release, and a trailing numeric
 * part above none (`1.0.1` > `1.0` > `1.0-rc1`).
 *
 * @param {string} a A version.
 * @param {string} b Another version.
 * @return {number} Negative when `a` is older, positive when newer, 0 when equal.
 */
export function compareVersions( a, b ) {
	const left = tokenize( a );
	const right = tokenize( b );

	for ( let i = 0; i < Math.max( left.length, right.length ); i++ ) {
		if ( i >= left.length ) {
			return isNumeric( right[ i ] ) ? -1 : 1;
		}
		if ( i >= right.length ) {
			return isNumeric( left[ i ] ) ? 1 : -1;
		}
		const difference = comparePart( left[ i ], right[ i ] );
		if ( difference !== 0 ) {
			return difference;
		}
	}
	return 0;
}

/**
 * Group `key = value` lines by their `[section]`.
 *
 * @param {string} toml Catalog contents.
 * @return {Map<string, Array<[string, string]>>} Section name to its entries.
 */
function splitSections( toml ) {
	const sections = new Map();
	let current;

	for ( const rawLine of toml.split( '\n' ) ) {
		const line = stripComment( rawLine ).trim();
		if ( ! line ) {
			continue;
		}
		const header = line.match( /^\[([\w.-]+)\]$/ );
		if ( header ) {
			current = [];
			sections.set( header[ 1 ], current );
			continue;
		}
		const entry = line.match( /^(['"]?)([\w.-]+)\1\s*=\s*(.+)$/ );
		if ( entry && current ) {
			current.push( [ entry[ 2 ], entry[ 3 ] ] );
		}
	}
	return sections;
}

/**
 * @param {string} line A catalog line.
 * @return {string} The line without a trailing `#` comment outside quotes.
 */
function stripComment( line ) {
	let quote;
	for ( let i = 0; i < line.length; i++ ) {
		const char = line[ i ];
		if ( quote ) {
			if ( char === quote ) {
				quote = undefined;
			}
		} else if ( char === '"' || char === "'" ) {
			quote = char;
		} else if ( char === '#' ) {
			return line.slice( 0, i );
		}
	}
	return line;
}

/**
 * Read a version from a plain string or a rich version table such as
 * `{ strictly = "1.0" }`.
 *
 * @param {string} value TOML value.
 * @return {string|undefined} The version.
 */
function readVersionValue( value ) {
	const plain = readString( value );
	if ( plain !== undefined ) {
		return plain;
	}
	const fields = readInlineTable( value );
	return fields?.strictly ?? fields?.require ?? fields?.prefer;
}

/**
 * Read a library in any catalog notation: `"group:name:version"`,
 * `{ module = "group:name", ... }`, or `{ group = "...", name = "...", ... }`,
 * with `version = "..."`, a rich `version = { ... }`, or `version.ref = "..."`.
 *
 * @param {string} value TOML value.
 * @return {{coordinate: string, version?: string, ref?: string}|undefined} The library.
 */
function readLibrary( value ) {
	const notation = readString( value );
	if ( notation !== undefined ) {
		const [ group, name, version ] = notation.split( ':' );
		return group && name
			? { coordinate: `${ group }:${ name }`, version }
			: undefined;
	}

	const fields = readInlineTable( value );
	if ( ! fields ) {
		return undefined;
	}
	const coordinate =
		fields.module ??
		( fields.group && fields.name
			? `${ fields.group }:${ fields.name }`
			: undefined );
	if ( ! coordinate ) {
		return undefined;
	}
	if ( fields[ 'version.ref' ] !== undefined ) {
		return { coordinate, ref: fields[ 'version.ref' ] };
	}
	// `readInlineTable` has already unquoted a plain version.
	const version = fields.version?.startsWith( '{' )
		? readVersionValue( fields.version )
		: fields.version;
	return { coordinate, version };
}

/**
 * @param {string} value TOML value.
 * @return {string|undefined} The string's contents, if `value` is a string.
 */
function readString( value ) {
	const match = value.trim().match( /^(["'])(.*)\1$/ );
	return match?.[ 2 ];
}

/**
 * Read a single-line inline table. Values are kept as strings: quoted values
 * are unquoted, and a nested table is returned as its source text.
 *
 * @param {string} value TOML value.
 * @return {Object<string, string>|undefined} The table's fields.
 */
function readInlineTable( value ) {
	const trimmed = value.trim();
	if ( ! trimmed.startsWith( '{' ) || ! trimmed.endsWith( '}' ) ) {
		return undefined;
	}
	const fields = {};
	const pattern = /([\w.-]+)\s*=\s*("[^"]*"|'[^']*'|\{[^}]*\})/g;
	for ( const [ , key, raw ] of trimmed.slice( 1, -1 ).matchAll( pattern ) ) {
		fields[ key ] = readString( raw ) ?? raw;
	}
	return fields;
}

/**
 * Split a version into parts at separators and digit/letter boundaries.
 *
 * @param {string} version A version.
 * @return {string[]} Lowercase parts.
 */
function tokenize( version ) {
	return version
		.toLowerCase()
		.split( /[.\-_+]/ )
		.flatMap( ( part ) => part.match( /\d+|[a-z]+/g ) ?? [] )
		.filter( ( part ) => ! RELEASE_QUALIFIERS.has( part ) );
}

/**
 * @param {string} part A version part.
 * @return {boolean} Whether the part is a number.
 */
function isNumeric( part ) {
	return /^\d+$/.test( part );
}

/**
 * @param {string} a A version part.
 * @param {string} b Another version part.
 * @return {number} Negative, positive, or 0, as for `compareVersions`.
 */
function comparePart( a, b ) {
	const aNumeric = isNumeric( a );
	const bNumeric = isNumeric( b );
	if ( aNumeric && bNumeric ) {
		return Math.sign( parseInt( a, 10 ) - parseInt( b, 10 ) );
	}
	// A number outranks a qualifier, as `1.0.1` is newer than `1.0-rc`.
	if ( aNumeric !== bNumeric ) {
		return aNumeric ? 1 : -1;
	}
	const rankA = QUALIFIER_RANKS[ a ] ?? OTHER_QUALIFIER_RANK;
	const rankB = QUALIFIER_RANKS[ b ] ?? OTHER_QUALIFIER_RANK;
	if ( rankA !== rankB ) {
		return Math.sign( rankA - rankB );
	}
	return a < b ? -1 : Number( a > b );
}
