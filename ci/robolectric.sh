#!/bin/bash
# Scarica le piattaforme Android usate da Robolectric senza risoluzioni concorrenti in JUnit.
set -euo pipefail
checks=$(realpath "$(dirname "$0")/robolectric.sha512")
mkdir -p "${ROBOLECTRIC_JARS:?Indica una cartella per le piattaforme JVM}"
cd "$ROBOLECTRIC_JARS"
while read -r hash file; do
  version=${file#android-all-instrumented-}
  path="org/robolectric/android-all-instrumented/${version%.jar}/$file"
  if echo "$hash  $file" | sha512sum --check --status 2>/dev/null; then continue; fi
  for central in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
    if curl --proto '=https' --proto-redir '=https' -fsSL --max-time 150 --retry 2 "$central/$path" -o "$file.part" &&
      echo "$hash  $file.part" | sha512sum --check; then
      mv "$file.part" "$file"
      break
    fi
  done
done < "$checks"
sha512sum --check "$checks"
