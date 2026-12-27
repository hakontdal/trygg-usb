#!/bin/zsh
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Byggjer TryggUSB.app på ein Mac med Apple-brikke.
# Krev: Xcode Command Line Tools, JDK 25 og Maven.
# Bruk: ./mac/pakking/bygg-mac.sh
# Resultat: build/mac/TryggUSB.app
#
# Appen blir signert lokalt («ad hoc»). Det krev ikkje Apple-medlemskap,
# men då er appen berre meint for maskinene dine, ikkje for utgjeving.

set -euo pipefail

rot="${0:A:h:h:h}"
ut="$rot/build/mac"
app="$ut/TryggUSB.app"
cd "$rot"

feil() { print -u2 "FEIL: $1"; exit 1; }

[[ "$(uname -s)" == Darwin ]] || feil "Skriptet må køyrast på ein Mac."
[[ "$(uname -m)" == arm64 ]] || feil "TryggUSB krev Mac med Apple-brikke."
xcrun --find swiftc >/dev/null 2>&1 || feil "Swift manglar. Køyr: xcode-select --install"
command -v mvn >/dev/null || feil "Maven manglar. Køyr: brew install maven"
if [[ -z "${JAVA_HOME:-}" ]] || ! "$JAVA_HOME/bin/java" -version 2>&1 | grep -q 'version "25'; then
	JAVA_HOME="$(/usr/libexec/java_home -v 25 2>/dev/null)" || feil "JDK 25 manglar. Køyr: brew install --cask temurin@25"
fi
"$JAVA_HOME/bin/java" -version 2>&1 | grep -q 'version "25' || feil "JDK 25 manglar. Køyr: brew install --cask temurin@25"
export JAVA_HOME

print "1/5 Byggjer Java-delen"
rm -rf "$ut"
mkdir -p "$ut/lib"
mvn -q -B -pl core,mac,app -am clean package dependency:copy-dependencies -DskipTests \
	-DincludeScope=runtime -DoutputDirectory="$ut/lib"
cp mac/target/tryggusb-mac-*.jar app/target/tryggusb-app-*.jar "$ut/lib/"
doble="$(ls "$ut/lib" | sed -E 's/-[0-9][^/]*\.jar$//' | sort | uniq -d)"
[[ -z "$doble" ]] || feil "To versjonar av same bibliotek: $doble"
hovudjar="$(basename "$ut"/lib/tryggusb-app-*.jar)"

print "2/5 Byggjer nøkkelhjelparen"
xcrun swiftc -O -target arm64-apple-macos15.0 mac/swift/trygg-nokkel.swift -o "$ut/trygg-nokkel"

print "3/5 Pakkar appen"
"$JAVA_HOME/bin/java" -Djava.awt.headless=true mac/pakking/Ikon.java "$ut/TryggUSB.iconset"
iconutil -c icns "$ut/TryggUSB.iconset" -o "$ut/TryggUSB.icns"
"$JAVA_HOME/bin/jpackage" \
	--type app-image \
	--dest "$ut" \
	--name TryggUSB \
	--app-version 1.0 \
	--icon "$ut/TryggUSB.icns" \
	--mac-package-identifier no.tryggusb.app \
	--input "$ut/lib" \
	--main-jar "$hovudjar" \
	--main-class no.tryggusb.app.Main \
	--java-options "--enable-native-access=ALL-UNNAMED" \
	--java-options "-Xmx512m"
mkdir -p "$app/Contents/Helpers"
cp "$ut/trygg-nokkel" "$app/Contents/Helpers/trygg-nokkel"

plist="$app/Contents/Info.plist"
sett() { plutil -replace "$1" "$2" "$3" "$plist"; }
sett LSUIElement -bool true
sett LSMinimumSystemVersion -string 27.0
sett NSRemovableVolumesUsageDescription -string "TryggUSB treng tilgang til USB-eininga for å opna det krypterte området."
# Utan FSKit er disken eit nettverksvolum for macOS (WebDAV på same maskin).
sett NSNetworkVolumesUsageDescription -string "TryggUSB viser dei opne filene som ein disk på denne Mac-en. Ingenting blir sendt over nettverket."
sett NSHumanReadableCopyright -string "TryggUSB, AGPL-3.0-or-later"

print "4/5 Signerer lokalt"
codesign --force --sign - --identifier no.tryggusb.nokkel "$app/Contents/Helpers/trygg-nokkel"
codesign --force --sign - --identifier no.tryggusb.app "$app"
codesign --verify --deep --strict "$app"

print "5/5 Prøver Secure Enclave"
"$app/Contents/Helpers/trygg-nokkel" --sjolvtest || print "Åtvaring: nøkkelprøva gjekk ikkje. TryggUSB kan ikkje opna USB-einingar på denne maskina."

print ""
print "Ferdig: $app"
print "Installer: cp -R \"$app\" /Applications/"
