# TryggUSB for Windows

Windows-delen av TryggUSB. Kjernen (`core/`) og vindauget (`app/`) er felles med Mac.

| Klasse | Kva han gjer |
|---|---|
| `WindowsPlatform` | Inngangen. Kjernen finn han med `ServiceLoader` |
| `TpmMachineKeyProvider`, `NCrypt` | Lagar og brukar maskinnøkkelen i TPM gjennom `ncrypt.dll` |
| `PollingUsbWatcher`, `UsbScanner`, `Volumes` | Finn USB-lagring og løyser ho ut |
| `WinFspMounter`, `WinFspInstallation` | Viser det opne innhaldet som disk, og kontrollerer WinFsp-versjonen |
| `SuspendListener` | Seier frå rett før dvale, slik at alt blir låst |
| `WindowsExtras`, `Registry` | Utløysing og start ved innlogging |
| `Diagnose` | Prøver alle delane på ei ekte maskin (`sjekk.cmd`) |

## Krav

- 64-bits Windows 10 eller 11 med TPM 2.0.
- WinFsp nyare enn 2.2.26112. Eldre versjonar har CVE-2026-7162 og blir avviste. Installasjonen av WinFsp krev elevert tilgang.
- TryggUSB sjølv krev ikkje elevert tilgang.

## Tryggleiksval

- Det finst ingen programvarenøkkel som reserve. Utan TPM stoppar programmet med ei forklaring.
- Nøkkelen er knytt til Windows-brukaren og kan ikkje eksporterast.
- Windows-bibliotek blir lasta med full sti frå `System32`.
- Disken blir montert slik at berre brukaren som låste opp, skal ha tilgang. **Dette må stadfestast på ekte Windows.**
- Volumnamnet kjem frå USB-eininga og blir vaska før det går til WinFsp, så det ikkje kan leggja til monteringsval.
- Startprogrammet fjernar miljøvariablar som kan få Java til å lasta framand kode.

## Bygg og test

```
mvn -B package                      # frå rotmappa, krev JDK 25
windows/packaging/build-package.sh <mappe med jar-filer> <Windows-køyretid> <utmappe>
```

`src/test/native/ncrypt_fake.c` etterliknar TPM-laget, så testane kan køyra utan TPM:

```
x86_64-w64-mingw32-gcc -shared -O2 -Wall -o ncrypt_fake.dll ncrypt_fake.c -lbcrypt
java -Dtryggusb.test.ncrypt=C:\sti\ncrypt_fake.dll ...
```

`ci/windows.yml` er ein GitHub Actions-jobb for ekte Windows. Kopier han til `.github/workflows/` når repositoryet er klart.

Gir lokal disk trøbbel, kan du prøva nettverksdisk med `-Dtryggusb.mount=network`.

## Kva som er prøvd

| Del | Wine | Ekte Windows |
|---|---|---|
| Kall til `ncrypt.dll`, format og nøkkelavleiing | Ja, mot etterlikna TPM | Nei |
| Ekte TPM | Finst ikkje i Wine | Nei |
| Disklista, volum-ID, register, filversjon, dvalevarsel | Ja, kalla blir godtekne | Nei |
| Å kjenna att USB-lagring | Berre logikken | Nei |
| WinFsp-montering | Finst ikkje i Wine | Nei |
| Utløysing av minnepinne | Nei | Nei |
