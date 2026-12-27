# TryggUSB for Mac

Krev macOS 27 eller nyare og Apple-brikke. Prøv alltid med testdata.

## Bygg appen

```zsh
xcode-select --install
brew install maven
brew install --cask temurin@25
./mac/pakking/bygg-mac.sh
```

Appen hamnar i `build/mac/TryggUSB.app`. Kopier han til `/Applications`.

Første gong appen les ein USB-pinne, spør macOS om lov. Svar ja.

## Delane

| Del | Kva han gjer |
|---|---|
| `swift/trygg-nokkel.swift` | Lagar og brukar nøkkelen i Secure Enclave. Einaste Swift-koden |
| `HelperKeyProvider` | Snakkar med `trygg-nokkel` over stdin og stdout |
| `DiskUtilUsbWatcher` | Ser etter nye volum i `/Volumes` og spør `diskutil` om dei er USB |
| `MacVolumeMounter` | Viser disken med FSKit eller WebDAV |
| `MacExtras` | Låsing ved dvale, utløysing og start ved innlogging |

## Korleis disken blir vist

1. **FSKit gjennom Cryptomator.** Er Cryptomator 1.20 eller nyare installert, blir tillegget derfrå brukt. Slå det på i Systeminnstillingar > Generelt > Påloggingsobjekt og utvidingar. Vel visinga **etter kategori**, og opne filsystemutvidingar. Brytaren i visinga etter app kan la vera å reagera. Disken kjem i `~/TryggUSB/`.
2. **WebDAV.** Reserve når FSKit ikkje verkar. Disken kjem i `/Volumes/`.

Vel sjølv når du feilsøkjer:

```zsh
JAVA_TOOL_OPTIONS="-Dtryggusb.mount=webdav" /Applications/TryggUSB.app/Contents/MacOS/TryggUSB
```

Eige FSKit-tillegg krev betalt medlemskap i Apple Developer Program, fordi `com.apple.developer.fskit.fsmodule` må stå i ein godkjend profil.

## Grenser du bør kjenna til

- Nøkkelen er bunden til Mac-en, ikkje til appen. Eit anna program på same brukarkonto kan be Secure Enclave bruka han, dersom det les referansen i `~/Library/Application Support/TryggUSB`.
- Referansen ligg i ei fil, ikkje i nøkkelringen. Den verna nøkkelringen krev ein app med profil frå Apple.
- Med WebDAV kan alle brukarkontoar på same Mac nå adressa på 127.0.0.1 så lenge disken er open. Ein tilfeldig del i adressa gjer henne umogleg å gjetta, men ho er synleg i utskrifta frå `mount`.
- Appen er signert lokalt. macOS kan difor spørja om lov på nytt etter kvar ny bygging.

## Testar

`mvn test` køyrer overalt. På Mac kan monteringa prøvast på ekte:

```zsh
TRYGGUSB_MONTER=webdav mvn -pl core,mac -am test
TRYGGUSB_MONTER=fskit mvn -pl core,mac -am test
```
