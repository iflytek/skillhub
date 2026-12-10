#!/bin/sh
# Render the release bundle for one tag and record digests for publication.
#
# Usage: render-release-bundle.sh <tag> <output-directory>
#
# Copies compose.release.yml, .env.release.example and scripts/runtime.sh into the output
# directory with "@SKILLHUB_RELEASE_TAG@" replaced by <tag>, verifies the two marked files
# agree, and writes release-bundle.json with their SHA-256 digests. Upload the three files
# from one output directory so the object store cannot mix releases.
set -eu

usage() {
  cat <<'EOF'
Usage: render-release-bundle.sh <tag> <output-directory>

<tag> must look like v0.2.31 or edge-20261210; "latest" and "edge" are not pinnable.
EOF
}

if [ "$#" -ne 2 ]; then
  usage >&2
  exit 2
fi

tag="$1"
output_dir="$2"

if ! printf '%s' "$tag" | grep -Eq '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$'; then
  echo "ERROR: unsupported bundle tag: $tag" >&2
  exit 2
fi
case "$tag" in
  latest|edge)
    echo "ERROR: $tag is a moving image alias, not a publishable bundle tag" >&2
    exit 2
    ;;
esac

here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$here/.." && pwd)
mkdir -p "$output_dir"
output_dir=$(CDPATH= cd -- "$output_dir" && pwd)

render() {
  source_file="$1"
  target_file="$2"
  awk -v tag="$tag" '{ gsub(/@SKILLHUB_RELEASE_TAG@/, tag); print }' \
    "$source_file" >"$target_file"
}

render "$repo_root/compose.release.yml" "$output_dir/compose.release.yml"
render "$repo_root/.env.release.example" "$output_dir/.env.release.example"
render "$repo_root/scripts/runtime.sh" "$output_dir/runtime.sh"
chmod +x "$output_dir/runtime.sh"

sh "$here/verify-release-bundle.sh" --strict --expected "$tag" \
  "$output_dir/compose.release.yml" "$output_dir/.env.release.example"

if grep -q '@SKILLHUB_RELEASE_TAG@' "$output_dir/compose.release.yml" \
  "$output_dir/.env.release.example" "$output_dir/runtime.sh"; then
  echo "ERROR: unrendered placeholder remains in the rendered bundle" >&2
  exit 1
fi

digest() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

compose_digest="$(digest "$output_dir/compose.release.yml")"
env_digest="$(digest "$output_dir/.env.release.example")"
runtime_digest="$(digest "$output_dir/runtime.sh")"

cat >"$output_dir/release-bundle.json" <<EOF
{
  "tag": "$tag",
  "files": {
    "compose.release.yml": "sha256:$compose_digest",
    ".env.release.example": "sha256:$env_digest",
    "runtime.sh": "sha256:$runtime_digest"
  }
}
EOF

echo "Rendered release bundle $tag in $output_dir"
echo "compose.release.yml   sha256:$compose_digest"
echo ".env.release.example sha256:$env_digest"
echo "runtime.sh            sha256:$runtime_digest"
echo "Upload all three files from this directory and read the digests back before announcing the release."