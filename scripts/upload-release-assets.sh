#!/usr/bin/env bash
# Uploads the given files as assets of the Forgejo release that triggered the workflow.
# Required environment variables:
#   API_URL     - Repository API URL, e.g. https://codeberg.org/api/v1/repos/owner/repo
#   RELEASE_ID  - ID of the release to attach the files to
#   TOKEN       - Token with write access to the repository releases
set -euo pipefail

for file in "$@"; do
  [ -f "$file" ] || continue
  name="$(basename "$file")"
  echo "Uploading $name..."
  curl --fail-with-body -sS -X POST \
    -H "Authorization: token $TOKEN" \
    -F "attachment=@$file" \
    "$API_URL/releases/$RELEASE_ID/assets?name=$name"
  echo
done
