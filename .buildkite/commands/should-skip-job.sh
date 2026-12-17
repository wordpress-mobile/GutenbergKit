#!/usr/bin/env bash

set -eu

run_job() { echo false; exit 0; }

[[ "${PIPELINE:-pipeline.yml}" == pipeline.yml && -z ${BUILDKITE_TAG:-} ]] || run_job
[[ -z ${NEW_VERSION:-} ]] || run_job
if [[ ${BUILDKITE_SOURCE:-} == webhook && ${BUILDKITE_PULL_REQUEST:-} =~ ^[0-9]+$ ]]; then
  changed_files=(pr_changed_files)
elif [[ -n ${2:-} ]]; then
  changed_files=(check_changed_files --base "$2")
else
  run_job
fi

patterns=('README.md' 'docs/*' '.github/CODEOWNERS' '.github/dependabot.yml')
case "$1" in
  web-lint)
    # Prettier also checks Markdown documentation.
    patterns=('.github/CODEOWNERS' 'ios/*' 'android/*')
    ;;
  web) patterns+=('ios/*' 'android/*') ;;
  ios) patterns+=('android/*') ;;
  android) patterns+=('ios/*') ;;
  *) exit 15 ;;
esac

"${changed_files[@]}" --all-match "${patterns[@]}" >&2 || run_job
echo 'No relevant files changed'
