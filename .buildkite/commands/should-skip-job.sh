#!/usr/bin/env bash

set -eu

run_job() { echo false; exit 0; }

patterns=('README.md' 'docs/*' '.github/CODEOWNERS' '.github/dependabot.yml')
case "${1:-}" in
  web-lint)
    # Prettier also checks Markdown documentation.
    patterns=('.github/CODEOWNERS' 'ios/*' 'android/*')
    ;;
  # Web tests read both native localization files. Android tests use iOS fixtures.
  web | android) ;;
  ios) patterns+=('android/*') ;;
  *) echo "Unknown job type: ${1:-}" >&2; exit 15 ;;
esac
[[ -n ${2:-} ]] || run_job

check_changed_files --base "$2" --all-match "${patterns[@]}" >&2 || run_job
echo 'No relevant files changed'
