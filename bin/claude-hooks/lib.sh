# Shared helpers for the Claude Code hooks in this directory. Source, don't run.

# Prints the root of the checkout that contains file $1, or fails when the file
# is outside this repository.
#
# Hooks resolve tools from the edited file's checkout rather than
# `$CLAUDE_PROJECT_DIR`, which stays at the session's starting directory after
# the session moves into a worktree. Comparing the shared Git directory with
# this script's own checkout matches every worktree of this repository and
# skips files in sibling working directories.
hook_checkout_root() {
    local root
    root=$(git -C "$(dirname "$1")" rev-parse --show-toplevel 2>/dev/null) || return 1
    [ "$(git_common_dir "$root")" = "$(git_common_dir "$(dirname "${BASH_SOURCE[0]}")")" ] || return 1
    printf '%s\n' "$root"
}

git_common_dir() {
    git -C "$1" rev-parse --path-format=absolute --git-common-dir 2>/dev/null
}
