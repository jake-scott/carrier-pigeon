#!/usr/bin/env bash
# Adds what's new to Gradle dependency verification: checksums and trusted
# PGP keys in gradle/verification-metadata.xml, and the keys themselves in
# gradle/verification-keyring.keys. Every Gradle build verifies dependencies
# against those two files and fails on anything missing; this is how they
# get updated.
#
# Run it after adding or changing a dependency, review the diff of both
# files, and commit them with the change:
#
#   scripts/update_dependency_verification.sh
#
# It resolves everything from an empty, temporary Gradle home, so nothing is
# taken on trust because your own cache already had it, which means
# downloading every dependency: allow a few minutes. Existing entries stay,
# so a Mac run keeps the Linux-only ones CI needs (aapt2) and the reverse.
#
# Review what it adds: a new trusted key or checksum is a new thing being
# trusted. Gradle trusts the key that signed an artifact as it finds it; a
# key server only proves it has that key, not who owns it.
#
# Options:
#   --fresh   start from an empty file, dropping entries nothing uses any
#             more. Only this platform's entries get written, so do it on
#             Linux and then run it again, without --fresh, on a Mac.
#   TASKS=... overrides the task list (every task CI and release.yml run).
#
# Two passes, because from an empty home the first leaves out some parent
# and BOM poms (bc-jdk18on-bom, guava-parent...): it takes the signature it
# found on Maven Central, but a normal build looks for one in the Google
# repository the pom is credited to, finds none, and fails for want of a
# checksum. The second pass, with everything downloaded, writes those.
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

fresh=false
for arg in "$@"; do
  case $arg in
    --fresh) fresh=true ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $arg (see --help)" >&2; exit 2 ;;
  esac
done

TASKS=${TASKS:-testProdDebugUnitTest assembleProdDebug lintProdDebug assembleDevRelease bundleInternalRelease bundleProdRelease assembleProdRelease}
read -r -a tasks <<<"$TASKS"

metadata=gradle/verification-metadata.xml
keyring=gradle/verification-keyring.keys

home=$(mktemp -d)
trap 'rm -rf "$home"' EXIT

if $fresh; then
  rm -f "$keyring" gradle/verification-keyring.gpg
  cat > "$metadata" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="https://schema.gradle.org/dependency-verification https://schema.gradle.org/dependency-verification/dependency-verification-1.4.xsd">
   <configuration>
      <verify-metadata>true</verify-metadata>
      <verify-signatures>true</verify-signatures>
      <keyring-format>armored</keyring-format>
      <key-servers>
         <key-server uri="https://keyserver.ubuntu.com"/>
         <key-server uri="https://keys.openpgp.org"/>
      </key-servers>
   </configuration>
   <components/>
</verification-metadata>
EOF
fi

for pass in first second; do
  echo "== Writing verification metadata ($pass pass)"
  GRADLE_USER_HOME=$home ./gradlew --no-daemon --no-build-cache \
    --write-verification-metadata pgp,sha256 --export-keys "${tasks[@]}"
done
# Gradle writes a binary copy of the keyring too; only the armored one is
# committed.
rm -f gradle/verification-keyring.gpg

# Gradle doesn't fail when it can't download a signing key: it marks the key
# ignored and trusts that artifact by checksum instead. When the key servers
# can't be reached that happens to every key. Refuse it.
if grep -Fq "reason=\"Key couldn't be downloaded from any key server\"" "$metadata"; then
  echo "Some signing keys couldn't be downloaded from the key servers (see the ignored-key entries in $metadata)." >&2
  echo "Check the servers are reachable, undo the change to $metadata and run again." >&2
  exit 1
fi
if [ "$(grep -c '<trusted-key ' "$metadata" || true)" -eq 0 ] ||
   ! grep -q 'BEGIN PGP PUBLIC KEY BLOCK' "$keyring" 2>/dev/null; then
  echo "No trusted keys, or no keyring, came out of this run." >&2
  exit 1
fi

echo
git status --short -- "$metadata" "$keyring"
echo "Review the diff, then commit both files with your change."
