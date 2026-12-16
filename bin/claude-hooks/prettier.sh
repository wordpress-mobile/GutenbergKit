#!/usr/bin/env bash

# Claude Code PostToolUse hook: format an edited file with Prettier.
#
# Reads the hook payload (JSON) on stdin and runs Prettier on the edited file.
# `--ignore-unknown` skips file types Prettier does not parse (e.g. Swift,
# Kotlin) without an error.
#
# Prettier runs from the edited file's checkout (see `hook_checkout_root`).
# Each checkout needs its own `node_modules` because `.prettierrc.cjs` loads
# `@wordpress/prettier-config` from it.

. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

f=$(jq -r '.tool_input.file_path // empty')
[ -n "$f" ] || exit 0

root=$(hook_checkout_root "$f") || exit 0
cd "$root" || exit 0

# A fresh worktree has no `node_modules` until `npm install` runs. Show the user
# a notice instead of failing the edit, except for native sources Prettier
# would skip anyway.
prettier=node_modules/.bin/prettier
if [ ! -x "$prettier" ]; then
    case "$f" in
        *.swift | *.kt | *.kts) exit 0 ;;
    esac
    printf '%s\n' '{"systemMessage": "Prettier not installed; run `npm install` to auto-format edits."}'
    exit 0
fi

# Prettier exits 2 on a parse error, which Claude Code would treat as a
# blocking error. Report any failure as non-blocking (exit 1) instead.
"$prettier" --write --ignore-unknown "$f" >/dev/null || exit 1
