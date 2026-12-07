#!/usr/bin/env node

/**
 * Fail when the Android library would push WordPress-Android onto a newer
 * dependency, SDK level, or Java version than it declares.
 *
 * Gradle resolves each module to the highest version any part of the build
 * requests, so a library dependency newer than the host app's silently
 * upgrades the app. Resolved versions are compared, not declared ones, so BOM-
 * managed modules and versions raised by other dependencies count too. Only
 * modules WordPress-Android declares a version for are compared; a BOM is
 * compared at its own version.
 *
 * The check fails only on a confirmed violation. When WordPress-Android's files
 * can't be fetched or read, it passes with a warning, so a change in that
 * repository can't block every pull request here.
 *
 * Reads the report `make check-android-deps` writes with the
 * `:Gutenberg:reportRuntimeDependencies` Gradle task.
 */
import { execFileSync } from 'child_process';
import { readFileSync } from 'fs';
import { dirname, join } from 'path';
import { fileURLToPath } from 'url';
import { error, info, warn } from '../src/utils/logger.js';
import {
	compareVersions,
	parseVersionCatalog,
} from './lib/gradle-version-catalog.js';

const rootDir = join( dirname( fileURLToPath( import.meta.url ) ), '..' );
const reportPath = join(
	rootDir,
	'android/Gutenberg/build/reports/runtime-dependencies.json'
);

const UPSTREAM = 'wordpress-mobile/WordPress-Android';
const UPSTREAM_REF = 'trunk';
const FETCH_TIMEOUT_MS = 30_000;

process.exitCode = await checkAndroidDependencies();

/**
 * Compare the library's report with WordPress-Android and report the outcome.
 *
 * @return {Promise<number>} Process exit code.
 */
async function checkAndroidDependencies() {
	const report = readReport();
	if ( ! report ) {
		return 1;
	}

	const [ catalog, buildScript ] = await Promise.all( [
		fetchUpstream( 'gradle/libs.versions.toml' ),
		fetchUpstream( 'build.gradle' ),
	] );

	const results = [
		...compareModules( report.modules, catalog ),
		...compareSettings( report, catalog, buildScript ),
	];

	const violations = results.filter( ( result ) => result.violation );
	const unchecked = results.filter( ( result ) => result.unchecked );

	for ( const { message } of unchecked ) {
		warn( message );
	}
	for ( const { message } of violations ) {
		error( message );
	}

	annotate( violations, unchecked );

	if ( violations.length > 0 ) {
		error(
			`Keep GutenbergKit at or below WordPress-Android's versions, or upgrade ${ UPSTREAM } first. ` +
				'To see which dependency pulls in a module, run `./android/gradlew -p ./android :Gutenberg:dependencies --configuration releaseRuntimeClasspath`.'
		);
		return 1;
	}

	const compared = results.filter( ( result ) => result.compared ).length;
	const summary = `Compared ${ compared } versions with ${ UPSTREAM }@${ UPSTREAM_REF }; none are ahead.`;
	if ( unchecked.length > 0 ) {
		warn(
			`${ summary } Passing without the checks above. If they keep failing, update this script to match ${ UPSTREAM }.`
		);
	} else {
		info( summary );
	}
	return 0;
}

/**
 * Read the report the Gradle task wrote. Failing here is this repository's own
 * problem, so it fails the check rather than passing it.
 *
 * @return {{modules: string[], compileSdk: string, minSdk: number, java: string}|undefined} The report.
 */
function readReport() {
	try {
		return JSON.parse( readFileSync( reportPath, 'utf8' ) );
	} catch ( readError ) {
		error(
			`Could not read ${ reportPath }: ${ readError.message }. Run \`make check-android-deps\`, which writes it first.`
		);
		return undefined;
	}
}

/**
 * Fetch a file from WordPress-Android's tracked branch.
 *
 * @param {string} path Repository-relative path.
 * @return {Promise<{path: string, contents?: string, failure?: string}>} The file, or why it could not be fetched.
 */
async function fetchUpstream( path ) {
	const url = `https://raw.githubusercontent.com/${ UPSTREAM }/${ UPSTREAM_REF }/${ path }`;
	try {
		const response = await fetch( url, {
			signal: AbortSignal.timeout( FETCH_TIMEOUT_MS ),
		} );
		if ( ! response.ok ) {
			return { path, failure: `HTTP ${ response.status }` };
		}
		return { path, contents: await response.text() };
	} catch ( fetchError ) {
		return { path, failure: fetchError.message };
	}
}

/**
 * Compare each resolved module with the version WordPress-Android declares.
 *
 * @param {string[]}                                            modules `group:name:version` entries.
 * @param {{path: string, contents?: string, failure?: string}} catalog WordPress-Android's catalog.
 * @return {Object[]} Comparison results.
 */
function compareModules( modules, catalog ) {
	if ( catalog.failure ) {
		return [
			notChecked(
				`Dependencies were not checked: could not fetch ${ catalog.path } (${ catalog.failure }).`
			),
		];
	}

	const { libraries, unresolved } = parseVersionCatalog( catalog.contents );
	const results = unresolved.map( ( { coordinate, ref } ) =>
		notChecked(
			`${ coordinate } was not checked: its version.ref "${ ref }" has no matching version in ${ catalog.path }.`
		)
	);

	let shared = 0;
	for ( const module of modules ) {
		const [ group, name, ours ] = module.split( ':' );
		const coordinate = `${ group }:${ name }`;
		const theirs = libraries.get( coordinate );
		if ( theirs === undefined || theirs === null ) {
			continue;
		}
		shared++;
		results.push(
			compare(
				coordinate,
				ours,
				theirs,
				`GutenbergKit resolves ${ coordinate } ${ ours }, newer than WordPress-Android's ${ theirs }. Gradle would silently upgrade WordPress-Android to it.`
			)
		);
	}

	// GutenbergKit and WordPress-Android always share modules such as
	// core-ktx, so finding none means the catalog changed in a way this
	// script doesn't understand, not that nothing could be ahead.
	if ( shared === 0 ) {
		results.push(
			notChecked(
				`Dependencies were not checked: ${ catalog.path } declares none of the library's ${ modules.length } runtime modules, so its format probably changed.`
			)
		);
	}
	return results;
}

/**
 * Compare compileSdk, minSdk, and the Java version.
 *
 * @param {{compileSdk: string, minSdk: number, java: string}}  report      The library's report.
 * @param {{path: string, contents?: string, failure?: string}} catalog     WordPress-Android's catalog.
 * @param {{path: string, contents?: string, failure?: string}} buildScript WordPress-Android's root build script.
 * @return {Object[]} Comparison results.
 */
function compareSettings( report, catalog, buildScript ) {
	const settings = [
		{
			name: 'compileSdk',
			ours: report.compileSdk,
			file: buildScript,
			read: ( contents ) =>
				contents.match(
					/\bcompileSdkVersion\s*=\s*(\d+(?:\.\d+)?)\b/
				)?.[ 1 ],
			impact: 'WordPress-Android would need the same compileSdk to adopt dependencies that require it.',
		},
		{
			name: 'minSdk',
			ours: String( report.minSdk ),
			file: buildScript,
			read: ( contents ) =>
				contents.match( /\bminSdkVersion\s*=\s*(\d+)\b/ )?.[ 1 ],
			impact: "WordPress-Android's manifest merge would fail.",
		},
		{
			name: 'Java',
			ours: report.java,
			file: catalog,
			read: ( contents ) =>
				parseVersionCatalog( contents ).versions.get( 'java' ),
			impact: 'WordPress-Android would need the same Java version to compile against the library.',
		},
	];

	return settings.map( ( { name, ours, file, read, impact } ) => {
		if ( file.failure ) {
			return notChecked(
				`${ name } was not checked: could not fetch ${ file.path } (${ file.failure }).`
			);
		}
		const theirs = read( file.contents );
		if ( theirs === undefined ) {
			return notChecked(
				`${ name } was not checked: could not find it in ${ file.path }, so its format probably changed.`
			);
		}
		return compare(
			name,
			ours,
			theirs,
			`GutenbergKit's ${ name } ${ ours } is higher than WordPress-Android's ${ theirs }. ${ impact }`
		);
	} );
}

/**
 * @param {string} name    What is compared.
 * @param {string} ours    GutenbergKit's version.
 * @param {string} theirs  WordPress-Android's version.
 * @param {string} message Explanation when GutenbergKit's version is higher.
 * @return {Object} Comparison result.
 */
function compare( name, ours, theirs, message ) {
	const violation = compareVersions( ours, theirs ) > 0;
	return { name, ours, theirs, compared: true, violation, message };
}

/**
 * @param {string} message Why something could not be compared.
 * @return {Object} Comparison result.
 */
function notChecked( message ) {
	return { unchecked: true, message };
}

/**
 * Surface the outcome on the Buildkite build page, where a passing step's
 * warnings would otherwise go unseen.
 *
 * @param {Object[]} violations Results where GutenbergKit is ahead.
 * @param {Object[]} skipped    Results that could not be compared.
 */
function annotate( violations, skipped ) {
	if ( ! process.env.BUILDKITE ) {
		return;
	}
	const sections = [
		[
			'error',
			'Android dependencies are ahead of WordPress-Android',
			violations,
		],
		[
			'warning',
			'Android dependency check could not compare everything',
			skipped,
		],
	];
	for ( const [ style, title, results ] of sections ) {
		if ( results.length === 0 ) {
			continue;
		}
		const body = [
			`**${ title }**`,
			'',
			...results.map( ( { message } ) => `- ${ message }` ),
		].join( '\n' );
		try {
			execFileSync(
				'buildkite-agent',
				[
					'annotate',
					'--style',
					style,
					'--context',
					`check-android-deps-${ style }`,
				],
				{ input: body }
			);
		} catch ( annotateError ) {
			warn( `Could not annotate the build: ${ annotateError.message }` );
		}
	}
}
