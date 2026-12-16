#!/usr/bin/env bash

# Claude Code PostToolUse hook: format an edited file with Prettier.
#
# Reads the hook payload (JSON) on stdin and runs the project's Prettier on the
# edited file. `--ignore-unknown` skips file types Prettier does not parse
# (e.g. Swift, Kotlin) without an error.
#
# Prettier is resolved from the project root rather than the session's current
# directory, which may be a subfolder such as `ios/`. A fresh worktree has no
# `node_modules` until `npm install` runs, so a missing Prettier shows the user
# a notice instead of failing the edit.

f=$(jq -r '.tool_input.file_path // empty')
[ -n "$f" ] || exit 0

cd "${CLAUDE_PROJECT_DIR:-.}" || exit 0

prettier=node_modules/.bin/prettier
if [ ! -x "$prettier" ]; then
    printf '%s\n' '{"systemMessage": "Prettier not installed; run `npm install` to auto-format edits."}'
    exit 0
fi

# Prettier exits 2 on a parse error, which Claude Code would treat as a
# blocking error. Report any failure as non-blocking (exit 1) instead.
"$prettier" --write --ignore-unknown "$f" >/dev/null || exit 1
