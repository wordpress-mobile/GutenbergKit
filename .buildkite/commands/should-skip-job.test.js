import { execFileSync } from 'node:child_process';
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it, expect, beforeAll, afterAll } from 'vitest';

const SCRIPT = join( __dirname, 'should-skip-job.sh' );

// Stands in for the CI toolkit's `check_changed_files`, matching the Bash
// patterns it is given against the paths in `CHANGED_FILES`, one per line.
const CHECK_CHANGED_FILES = `#!/usr/bin/env bash

set -eu

[[ $1 == --base ]] && shift 2
stdout=false
[[ $1 == --stdout ]] && { stdout=true; shift; }
mode=$1
shift
if [[ $mode == --all-match ]]; then result=true; else result=false; fi
while IFS= read -r file; do
  hit=false
  for pattern in "$@"; do
    [[ $file == $pattern ]] && hit=true
  done
  [[ $mode == --all-match && $hit == false ]] && result=false
  [[ $mode == --any-match && $hit == true ]] && result=true
done <<< "$CHANGED_FILES"
if [[ $stdout == true ]]; then echo "$result"; else [[ $result == true ]]; fi
`;

let stubDir;

beforeAll( () => {
	stubDir = mkdtempSync( join( tmpdir(), 'should-skip-job-' ) );
	const stub = join( stubDir, 'check_changed_files' );
	writeFileSync( stub, CHECK_CHANGED_FILES );
	chmodSync( stub, 0o755 );
} );

afterAll( () => {
	rmSync( stubDir, { recursive: true, force: true } );
} );

/**
 * Run the script for a push build compared against a base commit.
 *
 * @param {string}   job          The job group to decide for.
 * @param {string[]} changedFiles The paths the comparison reports as changed.
 * @return {string} The script's output: `false` to run the job, or the reason to skip it.
 */
function decide( job, changedFiles ) {
	return execFileSync( SCRIPT, [ job, 'base-sha' ], {
		encoding: 'utf8',
		stdio: [ 'ignore', 'pipe', 'ignore' ],
		env: {
			PATH: `${ stubDir }:${ process.env.PATH }`,
			BUILDKITE_SOURCE: 'trigger_job',
			CHANGED_FILES: changedFiles.join( '\n' ),
		},
	} ).trim();
}

describe( 'should-skip-job.sh', () => {
	it.each( [ 'web', 'ios', 'android' ] )(
		'skips %s when only CODEOWNERS changed',
		( job ) => {
			expect( decide( job, [ '.github/CODEOWNERS' ] ) ).toBe(
				'No relevant files changed'
			);
		}
	);

	it( 'runs Android when the iOS test fixtures its unit tests load change', () => {
		expect(
			decide( 'android', [
				'ios/Tests/GutenbergKitTests/Resources/post-test-case-1.json',
			] )
		).toBe( 'false' );
	} );

	it.each( [
		'ios/Sources/GutenbergKit/Sources/EditorLocalization.swift',
		'android/Gutenberg/src/main/res/values/strings.xml',
		'android/Gutenberg/src/main/java/org/wordpress/gutenberg/WebEditorStrings.kt',
	] )( 'runs web when %s, which its unit tests read, changes', ( path ) => {
		expect( decide( 'web', [ path ] ) ).toBe( 'false' );
	} );
} );
