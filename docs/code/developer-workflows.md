# Developer Workflows

This guide covers commit conventions, pull request guidelines, labeling workflows, and dependency rules in GutenbergKit.

## Commit Messages

This project follows the [Conventional Commits](https://www.conventionalcommits.org/) specification for commit messages and pull request titles.

Format: `<type>[optional scope][optional !]: <description>`

To signal a **breaking change**, append `!` after the type (and scope, if present):

```
feat!: remove deprecated editor bridge method
fix(api)!: change block serialization format
```

Common types:

| Type       | When to use                                |
| ---------- | ------------------------------------------ |
| `feat`     | New feature or capability                  |
| `fix`      | Bug fix                                    |
| `perf`     | Performance improvement                    |
| `test`     | Adding or updating tests                   |
| `docs`     | Documentation changes                      |
| `build`    | Build system or dependency changes         |
| `ci`       | CI/CD configuration changes                |
| `refactor` | Code restructuring without behavior change |
| `chore`    | Routine maintenance tasks                  |

Examples: `feat: add offline indicator`, `fix: resolve iOS retain cycle in async flow`

## Pull Requests

When creating a pull request:

1. **Use the PR template**: The template in `.github/PULL_REQUEST_TEMPLATE.md` provides the required structure.
2. **Assign a label**: Use `gh label list` to see available labels and select the most relevant one.
3. **Follow Conventional Commits**: The PR title should use the same format as commit messages above.

### Automatic Labeling

PRs are automatically labeled based on the Conventional Commits prefix in the title:

| Prefix                               | Label applied                    |
| ------------------------------------ | -------------------------------- |
| `feat`                               | `[Type] Enhancement`             |
| `fix`                                | `[Type] Bug`                     |
| `perf`                               | `[Type] Performance`             |
| `test`                               | `[Type] Automated Testing`       |
| `docs`                               | `[Type] Developer Documentation` |
| `build`, `ci`                        | `[Type] Build Tooling`           |
| `refactor`, `task`, `chore`, `style` | `[Type] Task`                    |
| any type with `!`                    | `[Type] Breaking Change`         |

If you manually apply a type label before the automation runs, your choice is respected — the workflow skips re-labeling when a conflicting type label is already present.

## Dependencies

### Android

Every `implementation` dependency of the `:Gutenberg` library reaches host apps at runtime. Gradle resolves each module to the highest version any part of a build requests, so a dependency newer here than in WordPress-Android silently upgrades WordPress-Android. GutenbergKit therefore never gets ahead of WordPress-Android on the dependencies it publishes.

The `Check Android Dependency Versions` CI step (`make check-android-deps`) enforces this. It resolves the library's release runtime classpath and fails when any module, `compileSdk`, `minSdk`, or the Java version is higher than WordPress-Android's `trunk` declares. Resolved versions are compared, so a module raised by another dependency, such as a BOM, fails too.

When it fails, keep the version at or below WordPress-Android's, or upgrade WordPress-Android first. To find what pulls in a module, run:

```bash
./android/gradlew -p ./android :Gutenberg:dependencies --configuration releaseRuntimeClasspath
```

When the check can't fetch or read WordPress-Android's files, it passes with a warning annotation on the Buildkite build rather than blocking every PR. Update `bin/check-android-dependencies.js` to match WordPress-Android's new layout.
