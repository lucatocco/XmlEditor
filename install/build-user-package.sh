#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────
#  XML Editor — pacchetto Linux per il singolo utente (no root)
#
#  Produce in target/installer/:
#    xmleditor-<versione>-linux-x64.tar.gz       sola app-image (gia' runtime incluso)
#    xmleditor-<versione>-linux-x64-user.tar.gz  bundle: app + install-user.sh
#                                                 + uninstall-user.sh + README
#  L'utente destinatario estrae il bundle e lancia ./install-user.sh:
#  tutto finisce in ~/.local, senza privilegi e senza rete.
#
#  Prerequisiti: JDK 21+ (jpackage) e Maven. Nessun fakeroot/sudo qui.
# ─────────────────────────────────────────────────────────────
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_DIR"

command -v mvn >/dev/null || { echo "Maven non trovato" >&2; exit 1; }
command -v jpackage >/dev/null || { echo "jpackage non trovato: serve un JDK 21+" >&2; exit 1; }
command -v tar >/dev/null || { echo "tar non trovato" >&2; exit 1; }

VERSION=$(sed -n 's|^[[:space:]]*<version>\(.*\)</version>.*|\1|p' pom.xml | head -1)
[ -n "$VERSION" ] || { echo "Versione non leggibile da pom.xml" >&2; exit 1; }

OUT="target/installer"
INPUT="target/jpackage-input"
APP_IMAGE="target/app-image"
BUNDLE_ROOT="target/user-bundle"
BUNDLE_NAME="xmleditor-${VERSION}-linux-x64"
BUNDLE_DIR="$BUNDLE_ROOT/$BUNDLE_NAME"

echo "Compilazione XML Editor ${VERSION} (profilo linux)…"
mvn clean package -q -P linux

rm -rf "$INPUT" "$OUT" "$APP_IMAGE" "$BUNDLE_ROOT"
mkdir -p "$INPUT" "$OUT" "$BUNDLE_DIR"
cp "target/XmlEditor-${VERSION}.jar" "$INPUT/"

echo "Generazione dell'immagine applicativa (runtime incluso)…"
jpackage \
    --type         app-image \
    --name         XmlEditor \
    --app-version  "$VERSION" \
    --input        "$INPUT" \
    --main-jar     "XmlEditor-${VERSION}.jar" \
    --main-class   it.touchinformatica.xmleditor.LauncherMain \
    --module-path  target/javafx-libs \
    --add-modules  javafx.controls,java.net.http,jdk.crypto.ec,java.logging \
    --java-options "-Dfile.encoding=UTF-8" \
    --icon         install/xmleditor.png \
    --dest         "$APP_IMAGE"

[ -x "$APP_IMAGE/XmlEditor/bin/XmlEditor" ] || {
    echo "Lanciatore mancante nell'immagine applicativa" >&2; exit 1; }

# Archivio semplice (compatibilita' con install-user.sh <archivio>)
tar -czf "$OUT/xmleditor-${VERSION}-linux-x64.tar.gz" -C "$APP_IMAGE" XmlEditor

# Bundle utente autonomo: estrai ed esegui ./install-user.sh
cp -r "$APP_IMAGE/XmlEditor" "$BUNDLE_DIR/"
cp install/install-user.sh install/uninstall-user.sh install/README-USER.txt install/xmleditor.png "$BUNDLE_DIR/"
chmod +x "$BUNDLE_DIR/install-user.sh" "$BUNDLE_DIR/uninstall-user.sh"
tar -czf "$OUT/xmleditor-${VERSION}-linux-x64-user.tar.gz" -C "$BUNDLE_ROOT" "$BUNDLE_NAME"

for archive in "$OUT"/*.tar.gz; do
    echo "Creato: $archive ($(du -h "$archive" | cut -f1))"
    if command -v sha256sum >/dev/null; then sha256sum "$archive"; fi
done
echo "Installazione utente (destinatario, senza root): estrarre il bundle *-user.tar.gz ed eseguire ./install-user.sh"
