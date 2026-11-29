#!/bin/zsh
# Cuts a release. GitHub builds it: this script only bumps the build number, commits, tags and
# pushes; .github/workflows/release.yml then runs the tests, builds the APK and publishes GitHub release v<version>
# with the APK attached.
#
# Release notes come first: write docs/release-notes/next.md in the KiteOS style (see
# docs/release-notes/README.md). The script refuses to release without it, puts the version
# in place of {{version}}, and commits it as docs/release-notes/v<version>.md with the bump;
# the workflow publishes that file as the release description.
#
#   tools/release.sh
#
# For a local APK that never leaves this machine, use tools/build-apk.sh instead.

set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO"

say() { printf '\n\033[1m== %s ==\033[0m\n' "$1"; }
die() { printf '\033[31merror:\033[0m %s\n' "$1" >&2; exit 1; }

say "Preflight"
if [[ -n "$(git status --porcelain)" ]]; then
    git status --short
    die "working tree is not clean — commit or stash first, so the release matches a commit"
fi
BRANCH=$(git branch --show-current)
[[ "$BRANCH" == main ]] || die "releases are cut from main (on '$BRANCH')"
gh auth status >/dev/null 2>&1 || die "gh is not signed in — run 'gh auth login'"
git fetch -q --tags origin main
[[ -z "$(git rev-list HEAD..origin/main)" ]] || die "main is behind origin/main — pull first"
echo "main @ $(git log -1 --format='%h %s')"
NOTES_NEXT=docs/release-notes/next.md
[[ -s "$NOTES_NEXT" ]] || die "write the release notes first: $NOTES_NEXT (see docs/release-notes/README.md)"
grep -q '^## ' "$NOTES_NEXT" || die "$NOTES_NEXT has no sections (## New, ## Changed, ## Fixed, ## Updating)"

say "Bump build number"
./gradlew :app:bumpBuildNumber --console=plain -q
CODE=$(sed -n 's/^buildNumber=//p' version.properties)
NAME="$(sed -n 's/^marketingVersion=//p' version.properties).$CODE"
TAG="v$NAME"
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
    git checkout -q -- version.properties
    die "tag $TAG already exists — check version.properties"
fi

say "Release notes"
NOTES="docs/release-notes/$TAG.md"
git mv "$NOTES_NEXT" "$NOTES"
sed -i.bak "s/{{version}}/$NAME/g" "$NOTES" && rm -f "$NOTES.bak"
head -1 "$NOTES"

say "Tag $TAG and push"
git add version.properties "$NOTES"
git commit -q -m "chore: release $NAME ($CODE)"
git tag -a "$TAG" -m "Files $NAME"
git push -q --atomic origin main "$TAG"

say "Done"
echo "GitHub is building $TAG. Follow it with:"
echo "  gh run watch -R iwankurnia/files-android \$(gh run list -R iwankurnia/files-android -w release -L 1 --json databaseId -q '.[0].databaseId')"
echo "Release page once it finishes: https://github.com/iwankurnia/files-android/releases/tag/$TAG"
