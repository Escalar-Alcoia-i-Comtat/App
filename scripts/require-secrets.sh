#!/usr/bin/env bash
# Fails if any of the given environment variables is empty, listing all the missing ones.
# Workflows pass their secrets as environment variables, so a missing secret is reported clearly, instead of breaking a
# later step with an unrelated error.
#
# Usage: require-secrets.sh NAME [NAME...]
set -euo pipefail

missing=()
for name in "$@"; do
  if [ -z "${!name:-}" ]; then
    missing+=("$name")
  fi
done

if [ ${#missing[@]} -gt 0 ]; then
  for name in "${missing[@]}"; do
    echo "::error::Missing secret $name. Add it in the repository settings, under Actions > Secrets."
  done
  exit 1
fi
echo "All ${#} required secrets are set."
