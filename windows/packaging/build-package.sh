#!/bin/bash
# Lagar den berbare Windows-pakken (zip). Køyr på Linux eller i GitHub Actions.
#
#   build-package.sh <mappe med jar-filer> <Windows-køyretid (mappe med bin/java.exe)> <utmappe>
#
# Krev x86_64-w64-mingw32-gcc, x86_64-w64-mingw32-windres og zip.
set -euo pipefail

if [[ $# -ne 3 ]]; then
    sed -n '2,7p' "$0"
    exit 2
fi
jars=$1; runtime=$2; out=$3
here=$(cd "$(dirname "$0")" && pwd)
name=TryggUSB-windows
[[ -f $runtime/bin/java.exe ]] || { echo "Fann ikkje $runtime/bin/java.exe" >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
root=$work/$name
mkdir -p "$root/app" "$out"
cp "$jars"/*.jar "$root/app/"
# Bibliotek for andre system.
rm -f "$root"/app/jfuse-linux-*.jar "$root"/app/jfuse-mac-*.jar
cp -r "$runtime" "$root/runtime"
cp "$here/sjekk.cmd" "$root/"
sed 's/$/\r/' "$here/LES-MEG.txt" > "$root/LES-MEG.txt"

(cd "$here" && x86_64-w64-mingw32-windres launcher.rc -O coff -o "$work/launcher.res")

compile() { # utfil hovudklasse java-program vent flagg...
    local target=$1 main=$2 java=$3 wait=$4
    shift 4
    x86_64-w64-mingw32-gcc -O2 -s -static -Wall -Werror \
        -DMAIN_CLASS="L\"$main\"" -DJAVA_EXE="L\"$java\"" -DWAIT="$wait" \
        -Wl,--nxcompat,--dynamicbase,--high-entropy-va "$@" -o "$target" "$here/launcher.c" "$work/launcher.res"
}
compile "$root/TryggUSB-sjekk.exe" no.tryggusb.windows.Diagnose java.exe 1 -mconsole
# Vindauget kjem frå modulen app. Utan han blir pakken berre ein sjekk.
if compgen -G "$root/app/tryggusb-app-*.jar" > /dev/null; then
    compile "$root/TryggUSB.exe" no.tryggusb.app.Main javaw.exe 0 -mwindows
fi

rm -f "$out/$name.zip"
(cd "$work" && zip -qr -X "$name.zip" "$name")
mv "$work/$name.zip" "$out/"
(cd "$out" && sha256sum "$name.zip" | tee "$name.zip.sha256")
