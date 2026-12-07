/**
 * Moves the Android library's shared runtime dependencies up to
 * WordPress-Android's versions by reconciling a single pull request. Run by
 * `.github/workflows/android-toolchain-sync.yml`.
 *
 * These dependencies reach host apps at runtime, and Gradle resolves a host
 * app to the highest version requested, so GutenbergKit follows
 * WordPress-Android instead of Dependabot. WordPress-Android adopts a version
 * first, under its own stricter lint and app tests; this job then catches
 * GutenbergKit up. `make check-android-deps` stops it from getting ahead.
 */
import {
	compareVersions,
	parseVersionCatalog,
	setCatalogVersion,
} from '../../bin/lib/gradle-version-catalog.js';

const UPSTREAM = 'wordpress-mobile/WordPress-Android';
const UPSTREAM_REF = 'trunk';
const CATALOG = 'android/gradle/libs.versions.toml';
const BASE = 'trunk';
const BRANCH = 'build/align-android-dependencies';
const TITLE = 'build(deps): align Android dependencies with WordPress-Android';
// Starts every pull request body, followed by the target versions.
const MARKER = '<!-- android-dependency-alignment';
const LABELS = [ 'dependencies', 'Android', '[Type] Build Tooling' ];

/**
 * The `:Gutenberg` runtime dependencies WordPress-Android also declares.
 * `.github/dependabot.yml` ignores the same coordinates; keep them in step.
 */
export const SHARED_RUNTIME = [
	'androidx.activity:activity-compose',
	'androidx.appcompat:appcompat',
	'androidx.compose:compose-bom',
	'androidx.core:core-ktx',
	'androidx.webkit:webkit',
	'com.google.android.material:material',
	'com.google.code.gson:gson',
	'com.squareup.okhttp3:okhttp',
	'org.jetbrains.kotlinx:kotlinx-coroutines-android',
	'org.jsoup:jsoup',
];

/**
 * Opens, updates, or closes the alignment pull request to match the versions.
 *
 * @param {Object} options
 * @param {Object} options.github  Authenticated Octokit client.
 * @param {Object} options.context Workflow run context.
 * @param {Object} options.core    GitHub Actions toolkit.
 */
export default async function alignAndroidDependencies( {
	github,
	context,
	core,
} ) {
	const { owner, repo } = context.repo;
	const local = { owner, repo, ref: BASE };
	const [ upstreamOwner, upstreamRepo ] = UPSTREAM.split( '/' );
	const upstream = {
		owner: upstreamOwner,
		repo: upstreamRepo,
		ref: UPSTREAM_REF,
	};

	const catalog = await readFile( github, local, CATALOG );
	const updates = findUpdates(
		parseVersionCatalog( catalog ),
		parseVersionCatalog(
			await readFile( github, upstream, 'gradle/libs.versions.toml' )
		),
		core
	);

	const pulls = await github.paginate( github.rest.pulls.list, {
		owner,
		repo,
		head: `${ owner }:${ BRANCH }`,
		base: BASE,
		state: 'all',
		per_page: 100,
	} );
	const existing = pulls.find( ( pull ) => pull.state === 'open' );

	if ( updates.length === 0 ) {
		core.info( 'Shared runtime dependencies match WordPress-Android.' );
		if ( existing ) {
			await closePull( github, context, existing );
		}
		return;
	}

	const aligned = updates.reduce(
		( contents, { key, to } ) => setCatalogVersion( contents, key, to ),
		catalog
	);
	const marker = markerFor( updates );
	const body = `${ marker }\n${ buildBody( updates, context ) }`;

	if ( existing ) {
		const branchCatalog = await readFile(
			github,
			{ owner, repo, ref: BRANCH },
			CATALOG
		);
		// Leave the branch alone while its versions are current, so fixes
		// pushed to it, such as a compileSdk bump a dependency needs, survive.
		if ( branchCatalog !== aligned ) {
			await pushBranch( github, context, aligned, updates );
			core.info( `Updated the branch of #${ existing.number }.` );
		}
		if ( normalizeBody( existing.body ) !== body ) {
			await github.rest.pulls.update( {
				owner,
				repo,
				pull_number: existing.number,
				title: TITLE,
				body,
			} );
			core.info( `Updated #${ existing.number }.` );
		}
		return;
	}

	// Newest first, so the first match is the most recent alignment PR.
	const [ latest ] = pulls;
	if (
		latest &&
		! latest.merged_at &&
		normalizeBody( latest.body ).startsWith( `${ marker }\n` )
	) {
		core.info(
			`#${ latest.number } was closed without merging for these versions.`
		);
		return;
	}

	await pushBranch( github, context, aligned, updates );
	const { data: created } = await github.rest.pulls.create( {
		owner,
		repo,
		head: BRANCH,
		base: BASE,
		title: TITLE,
		body,
	} );
	await github.rest.issues.addLabels( {
		owner,
		repo,
		issue_number: created.number,
		labels: LABELS,
	} );
	core.info( `Opened #${ created.number }.` );
}

/**
 * Reads a file at a ref.
 *
 * @param {Object} github         Authenticated Octokit client.
 * @param {Object} location       Where to read from.
 * @param {string} location.owner Repository owner.
 * @param {string} location.repo  Repository name.
 * @param {string} location.ref   Branch name.
 * @param {string} path           Repository-relative file path.
 * @return {Promise<string>} The file contents.
 */
async function readFile( github, { owner, repo, ref }, path ) {
	try {
		const { data } = await github.rest.repos.getContent( {
			owner,
			repo,
			path,
			ref,
			mediaType: { format: 'raw' },
		} );
		return data;
	} catch ( error ) {
		throw new Error(
			`Could not read ${ path } from ${ owner }/${ repo }@${ ref }: ${ error.message }`
		);
	}
}

/**
 * Find the shared dependencies where GutenbergKit is behind WordPress-Android.
 *
 * Updates are grouped by `[versions]` key, since one key can serve several
 * libraries. A key moves to the lowest version WordPress-Android declares for
 * any of its libraries, so none of them gets ahead.
 *
 * @param {Object} ours   GutenbergKit's parsed catalog.
 * @param {Object} theirs WordPress-Android's parsed catalog.
 * @param {Object} core   GitHub Actions toolkit.
 * @return {Array<{key: string, from: string, to: string, coordinates: string[]}>} Version changes.
 */
function findUpdates( ours, theirs, core ) {
	const byKey = new Map();

	for ( const coordinate of SHARED_RUNTIME ) {
		const key = ours.refs.get( coordinate );
		if ( ! key ) {
			throw new Error(
				`${ coordinate } has no version.ref in ${ CATALOG }. Update SHARED_RUNTIME in this script.`
			);
		}
		const from = ours.libraries.get( coordinate );
		const to = theirs.libraries.get( coordinate );
		if ( ! to ) {
			core.warning(
				`${ UPSTREAM } declares no version for ${ coordinate }, so it was not aligned. If it dropped the dependency, remove it from SHARED_RUNTIME and the Dependabot ignore list.`
			);
			continue;
		}
		core.info( `${ coordinate }: ours=${ from } theirs=${ to }` );

		const update = byKey.get( key ) ?? { key, from, coordinates: [] };
		update.coordinates.push( coordinate );
		if ( ! update.to || compareVersions( to, update.to ) < 0 ) {
			update.to = to;
		}
		byKey.set( key, update );
	}

	return [ ...byKey.values() ].filter(
		( { from, to } ) => compareVersions( from, to ) < 0
	);
}

/**
 * Closes an alignment PR that no longer has anything to change, and deletes its
 * branch.
 *
 * @param {Object} github  Authenticated Octokit client.
 * @param {Object} context Workflow run context.
 * @param {Object} pull    The open pull request.
 */
async function closePull( github, context, pull ) {
	const { owner, repo } = context.repo;
	await github.rest.issues.createComment( {
		owner,
		repo,
		issue_number: pull.number,
		body: `${ CATALOG } already matches WordPress-Android. Closing.`,
	} );
	await github.rest.pulls.update( {
		owner,
		repo,
		pull_number: pull.number,
		state: 'closed',
	} );
	await github.rest.git.deleteRef( {
		owner,
		repo,
		ref: `heads/${ BRANCH }`,
	} );
}

/**
 * @param {Array<{key: string, to: string}>} updates Version changes.
 * @return {string} A hidden comment identifying the PR and its target versions.
 */
function markerFor( updates ) {
	const versions = updates.map( ( { key, to } ) => `${ key }=${ to }` );
	return `${ MARKER } ${ versions.join( ' ' ) } -->`;
}

/**
 * @param {Array<{key: string, from: string, to: string, coordinates: string[]}>} updates Version changes.
 * @param {Object}                                                                context Workflow run context.
 * @return {string} The pull request body.
 */
function buildBody( updates, context ) {
	const { owner, repo } = context.repo;
	const rows = updates.flatMap( ( { from, to, coordinates } ) =>
		coordinates.map(
			( coordinate ) =>
				`| \`${ coordinate }\` | \`${ from }\` | \`${ to }\` |`
		)
	);
	return [
		`Moves the Android library's shared runtime dependencies up to [${ UPSTREAM }](https://github.com/${ UPSTREAM }/blob/${ UPSTREAM_REF }/gradle/libs.versions.toml)'s versions.`,
		'',
		'| Dependency | GutenbergKit | WordPress-Android |',
		'| --- | --- | --- |',
		...rows,
		'',
		'These follow WordPress-Android instead of Dependabot, because Gradle resolves a host app to the highest version a library requests. See [Dependencies](https://github.com/' +
			`${ owner }/${ repo }/blob/trunk/docs/code/developer-workflows.md#dependencies).`,
		'',
		'If CI fails, the bump needs more than a version change, such as a higher `compileSdk`. Push the fix to this branch; it is only rewritten when the target versions change.',
		'',
		'To defer this, close the PR. A new one opens only when these versions change.',
		'',
		`<sub>Opened by [\`${ context.workflow }\`](https://github.com/${ owner }/${ repo }/blob/trunk/.github/workflows/android-toolchain-sync.yml).</sub>`,
	].join( '\n' );
}

/**
 * Points the alignment branch at a single commit on top of the base branch
 * that updates the catalog.
 *
 * @param {Object}                                         github   Authenticated Octokit client.
 * @param {Object}                                         context  Workflow run context.
 * @param {string}                                         contents The aligned catalog.
 * @param {Array<{key: string, from: string, to: string}>} updates  Version changes.
 */
async function pushBranch( github, context, contents, updates ) {
	const { owner, repo } = context.repo;
	const { data: baseRef } = await github.rest.git.getRef( {
		owner,
		repo,
		ref: `heads/${ BASE }`,
	} );
	const parent = baseRef.object.sha;
	const { data: parentCommit } = await github.rest.git.getCommit( {
		owner,
		repo,
		commit_sha: parent,
	} );
	const { data: tree } = await github.rest.git.createTree( {
		owner,
		repo,
		base_tree: parentCommit.tree.sha,
		tree: [
			{ path: CATALOG, mode: '100644', type: 'blob', content: contents },
		],
	} );
	const message = [
		TITLE,
		'',
		...updates.map(
			( { key, from, to } ) => `- \`${ key }\`: ${ from } → ${ to }`
		),
	].join( '\n' );
	const { data: commit } = await github.rest.git.createCommit( {
		owner,
		repo,
		message,
		tree: tree.sha,
		parents: [ parent ],
	} );

	try {
		await github.rest.git.updateRef( {
			owner,
			repo,
			ref: `heads/${ BRANCH }`,
			sha: commit.sha,
			force: true,
		} );
	} catch ( error ) {
		if ( error.status !== 422 ) {
			throw error;
		}
		await github.rest.git.createRef( {
			owner,
			repo,
			ref: `refs/heads/${ BRANCH }`,
			sha: commit.sha,
		} );
	}
}

/**
 * GitHub stores PR bodies with CRLF line endings.
 *
 * @param {string|null} body PR body from the API.
 * @return {string} The body with LF line endings.
 */
function normalizeBody( body ) {
	return ( body ?? '' ).replace( /\r\n/g, '\n' );
}
