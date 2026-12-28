#!/usr/bin/env bash
# Prints the "Changes" section of a release's notes: every commit since the previous version's release tag.
# usage: scripts/release_notes.sh <version> [commit]     e.g. scripts/release_notes.sh 0.1.2
#   The previous version is the highest v* tag below <version>. Each commit is listed by its subject line, with
#   its "- " bullet lines underneath (indented continuation lines joined on). No earlier tag: everything up to
#   <commit> (default HEAD).
# Needs the full history and tags (actions/checkout with fetch-depth: 0).
set -euo pipefail
V=${1:?version}; HEAD_REF=${2:-HEAD}
prev=$(git tag -l 'v*' | sed 's/^v//' | { cat; echo "$V"; } | sort -uV | awk -v v="$V" '$0 == v { print last; exit } { last = $0 }')
if [ -n "$prev" ]; then range="v$prev..$HEAD_REF"; echo "## Changes since v$prev"
else range="$HEAD_REF"; echo "## Changes"; fi
echo
n=0
while IFS= read -r sha; do
    n=$((n + 1))
    echo "- $(git log -1 --format=%s "$sha") (${sha::7})"
    # each "- " bullet, with the indented lines that continue it joined on
    git log -1 --format=%b "$sha" | awk '
        /^[ \t]*- / { if (b != "") print b; sub(/^[ \t]*- /, ""); b = "  - " $0; next }
        b != "" && /^[ \t]+[^ \t-]/ { sub(/^[ \t]+/, ""); b = b " " $0; next }
        { if (b != "") print b; b = "" }
        END { if (b != "") print b }' || true
done < <(git rev-list --reverse --no-merges "$range")
[ "$n" -gt 0 ] || echo "- No code changes; rebuilt."
if [ -n "$prev" ]; then
    url=$(git remote get-url origin 2>/dev/null | sed -E 's#(git@github.com:|https://github.com/)#https://github.com/#; s#\.git$##')
    [ -n "$url" ] && { echo; echo "Full diff: $url/compare/v$prev...${HEAD_REF/#HEAD/$(git rev-parse --short HEAD)}"; }
fi
