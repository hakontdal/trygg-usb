# TryggUSB-kjernen

Felles kode for Mac og Windows. Kjernen veit ingenting om Secure Enclave, TPM eller montering. Det kjem frå plattformdelane gjennom `no.tryggusb.core.platform`.

## Bygg og test

```sh
export JAVA_HOME=/sti/til/jdk-25
mvn -pl core test
```

## Kva ligg kvar

| Klasse | Oppgåve |
|---|---|
| `TryggUsb` | Automatikken som vindauget brukar: USB inn, lås opp, monter, lås att |
| `Cli` | Kommandolinja |
| `UsbDrive` | Reglane for éi eining: opna, oppretta, ny maskin, fjerna maskin |
| `AccessContent` | Innhaldet i tilgangsfila, og kontrollen av det |
| `Jwe` | Krypteringa av tilgangsfila (JWE-standarden) |
| `AccessStore` | Trygg skriving av dei to kopiane |
| `VaultFiles` | Cryptomator-kvelven: oppretta, opna, kopiera til ny nøkkel |
| `LocalStore` | Det maskina hugsar om kvar eining |
| `RecoveryKey`, `Bip39` | Dei 24 gjenopprettingsorda |

Reglane står i `docs/nokkeldesign.md`. Plattformgrensesnittet står i `docs/grensesnitt.md`.

## Kva testane dekkjer

- Testvektorane i `docs/testvektorar` og kryssjekk mot biblioteket Nimbus JOSE.
- Endring av kvar einaste byte i tilgangsfila.
- Simulert straumbrot etter kvart delsteg ved oppretting, ny maskin og fjerning.
- Forfalska og tilbakelagde tilgangsfiler.
- Automatikken med liksommaskiner.

## Kjende avgrensingar

- Straumbrot er simulert i programvare, ikkje prøvd med ekte USB-einingar.
- Skjulte-merket på filer på Windows blir ikkje med over når alt blir kryptert på nytt.
- Java kan ha kopiar av nøklar i minnet som ikkje kan overskrivast.
- Koden er ikkje vurdert av ein ekstern fagperson. Bruk berre testdata.

## Tredjepart

Ordlista `bip39-english.txt` er den engelske BIP-39-lista, henta frå Python-pakken `mnemonic` 0.21 (MIT-lisens).
