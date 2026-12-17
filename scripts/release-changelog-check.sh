#!/usr/bin/env bash
# Fails when CHANGELOG.md has no section for the release version.
set -euo pipefail

tag="${1:-}"
changelog="${2:-CHANGELOG.md}"
if [ -z "$tag" ]; then
  echo "usage: $0 <tag> [changelog]" >&2
  exit 2
fi
version="${tag#v}"
if ! grep -qE "^## \[?${version}\]?([[:space:]]|$)" "$changelog"; then
  echo "CHANGELOG.md has no section for $version" >&2
  exit 1
fi
echo "CHANGELOG.md has a section for $version"
