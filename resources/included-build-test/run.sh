#!/usr/bin/env bash
# Verifies that another build can include Smack, also via a symbolic link
# and with Gradle's configuration cache.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."

tmp_dir=$(mktemp -d)
trap 'rm -rf "$tmp_dir"' EXIT

ln -s "$PWD" "$tmp_dir/smack"

# See GitCommitValueSource in settings.gradle.
revision="non-git build"
if [[ -e .git ]]; then
	revision=$(git describe --always --tags --dirty=+)
fi

# The second run must reuse the configuration cache.
for _ in 1 2; do
	# Not quoted, as GRADLE may contain options.
	${GRADLE:-./gradlew} -p resources/included-build-test -PsmackDir="$tmp_dir/smack" \
		--configuration-cache printSmackVersion | tee "$tmp_dir/log"
	grep -qF "($revision " "$tmp_dir/log" || {
		echo "The version of Smack does not contain the revision '$revision'" >&2
		exit 1
	}
done
grep -qF "Reusing configuration cache." "$tmp_dir/log" || {
	echo "The configuration cache was not reused" >&2
	exit 1
}
