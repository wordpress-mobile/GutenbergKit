#!/usr/bin/env bash

# Claude Code PostToolUse hook: format an edited file with Prettier.
#
# Reads the hook payload (JSON) on stdin and runs Prettier on the edited file.
# `--ignore-unknown` skips file types Prettier does not parse (e.g. Swift,
# Kotlin) without an error.
#
# Prettier is resolved from the edited file's checkout rather than
# `$CLAUDE_PROJECT_DIR`, which stays at the session's starting directory after
# the session moves into a worktree. Each checkout needs its own `node_modules`
# because `.prettierrc.cjs` loads `@wordpress/prettier-config` from it.

f=$(jq -r '.tool_input.file_path // empty')
[ -n "$f" ] || exit 0

root=$(git -C "$(dirname "$f")" rev-parse --show-toplevel 2>/dev/null) || exit 0

# Leave files in other repositories (e.g. sibling working directories) alone.
# Comparing the shared Git directory still matches every worktree of this one.
common_dir() {
    git -C "$1" rev-parse --path-format=absolute --git-common-dir 2>/dev/null
}
[ "$(common_dir "$root")" = "$(common_dir "${CLAUDE_PROJECT_DIR:-.}")" ] || exit 0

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
