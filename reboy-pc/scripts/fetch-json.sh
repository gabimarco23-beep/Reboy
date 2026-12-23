#!/usr/bin/env bash
# org.json pour les tests, depuis Maven Central ou son miroir : repo1.maven.org refuse parfois (erreur 429).
# Usage : fetch-json.sh <fichier de sortie>
set -euo pipefail
path=org/json/json/20240303/json-20240303.jar
for base in https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2; do
  if curl -fsSL --retry 3 -o "$1" "$base/$path" &&
    echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $1" | sha256sum -c --quiet; then
    exit 0
  fi
done
exit 1
