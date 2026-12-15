import { describe, expect, it } from 'vitest';
import alignAndroidDependencies, {
	SHARED_RUNTIME,
} from './android-dependency-alignment.js';

const BASE_VERSION = '1.0.0';

/**
 * A catalog declaring every shared runtime dependency through its own
 * `version.ref`, all at `BASE_VERSION` unless overridden.
 *
 * @param {Object<string, string>} overrides Versions by coordinate.
 * @param {string}                 extra     Extra lines under `[versions]`.
 * @return {string} Catalog contents.
 */
function catalog( overrides = {}, extra = '' ) {
	const keyFor = ( coordinate ) => coordinate.replace( /[:.]/g, '-' );
	const versions = SHARED_RUNTIME.map(
		( coordinate ) =>
			`${ keyFor( coordinate ) } = "${
				overrides[ coordinate ] ?? BASE_VERSION
			}"`
	);
	const libraries = SHARED_RUNTIME.map( ( coordinate ) => {
		const [ group, name ] = coordinate.split( ':' );
		return `${ keyFor(
			coordinate
		) } = { group = "${ group }", name = "${ name }", version.ref = "${ keyFor(
			coordinate
		) }" }`;
	} );
	return [
		'[versions]',
		...versions,
		extra,
		'',
		'[libraries]',
		...libraries,
		'',
	].join( '\n' );
}

/**
 * An Octokit stand-in with one open alignment PR, recording branch writes.
 *
 * @param {Object} catalogs
 * @param {string} catalogs.trunk    GutenbergKit's catalog on `trunk`.
 * @param {string} catalogs.branch   The catalog on the alignment branch.
 * @param {string} catalogs.upstream WordPress-Android's catalog.
 * @return {{github: Object, branchWrites: Object[]}} The client and its writes.
 */
function githubWithOpenPull( { trunk, branch, upstream } ) {
	const branchWrites = [];
	const github = {
		paginate: async () => [
			{ number: 1, state: 'open', body: '', merged_at: null },
		],
		rest: {
			pulls: { list: () => {}, update: async () => {} },
			repos: {
				getContent: async ( { repo, ref } ) => {
					if ( repo === 'WordPress-Android' ) {
						return { data: upstream };
					}
					return { data: ref === 'trunk' ? trunk : branch };
				},
			},
			git: {
				getRef: async () => ( { data: { object: { sha: 'trunk' } } } ),
				getCommit: async () => ( { data: { tree: { sha: 'tree' } } } ),
				createTree: async () => ( { data: { sha: 'new-tree' } } ),
				createCommit: async () => ( { data: { sha: 'new-commit' } } ),
				updateRef: async ( args ) => branchWrites.push( args ),
			},
		},
	};
	return { github, branchWrites };
}

const context = {
	repo: { owner: 'wordpress-mobile', repo: 'GutenbergKit' },
	workflow: 'Android Toolchain Sync',
};
const core = { info() {}, warning() {} };

describe( 'alignAndroidDependencies with an open alignment PR', () => {
	const webkit = 'androidx.webkit:webkit';
	const upstream = catalog( { [ webkit ]: '1.1.0' } );

	it( 'rewrites the branch when the target versions change', async () => {
		const { github, branchWrites } = githubWithOpenPull( {
			trunk: catalog(),
			branch: catalog( { [ webkit ]: '1.0.5' } ),
			upstream,
		} );

		await alignAndroidDependencies( { github, context, core } );

		expect( branchWrites ).toHaveLength( 1 );
	} );

	it( 'keeps the branch when trunk changed an unrelated version', async () => {
		const { github, branchWrites } = githubWithOpenPull( {
			trunk: catalog( {}, 'junit = "4.13.3"' ),
			branch: catalog( { [ webkit ]: '1.1.0' }, 'junit = "4.13.2"' ),
			upstream,
		} );

		await alignAndroidDependencies( { github, context, core } );

		expect( branchWrites ).toEqual( [] );
	} );

	it( 'keeps a fix pushed to the branch that edits the catalog', async () => {
		const { github, branchWrites } = githubWithOpenPull( {
			trunk: catalog(),
			branch: catalog( { [ webkit ]: '1.1.0' }, 'pushed-fix = "1.0"' ),
			upstream,
		} );

		await alignAndroidDependencies( { github, context, core } );

		expect( branchWrites ).toEqual( [] );
	} );
} );
