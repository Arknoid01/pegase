#!/usr/bin/env bash
# Sauvegarde datée de la mémoire d'Orbe (téléphone) vers /mnt/jeux/backups/orbe/AAAA-MM-JJ-HHMM/.
# À lancer avant tout essai qui écrit dans les fiches, le carnet ou les souvenirs.
#   tools/sauver_memoire.sh [serial_adb]
set -euo pipefail
PKG=com.pegasuscorp.orbe
SERIAL="${1:-}"
A=(adb); [ -n "$SERIAL" ] && A=(adb -s "$SERIAL")
"${A[@]}" get-state >/dev/null
DEST="/mnt/jeux/backups/orbe/$(date +%Y-%m-%d-%H%M)"
mkdir -p "$DEST"
# run-as : APK debug uniquement. tar sur le téléphone, flux binaire vers le PC.
# Seuls les chemins existants sont listés (un chemin absent corrompt le flux tar).
"${A[@]}" exec-out run-as "$PKG" sh -c 'tar -cf - $(ls -d files/memory files/chatbot files/training shared_prefs/memory_repository.xml 2>/dev/null)' \
  > "$DEST/orbe-data.tar" 2>"$DEST/erreurs.txt" || true
if [ ! -s "$DEST/orbe-data.tar" ]; then echo "Sauvegarde vide : voir $DEST/erreurs.txt" >&2; exit 1; fi
tar -tf "$DEST/orbe-data.tar" | wc -l | xargs echo "fichiers sauvegardés :"
echo "$DEST"
