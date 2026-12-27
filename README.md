# TryggUSB

Open kjeldekode-app for trygg bruk av vanlege USB-einingar på Mac og Windows. Maskina di er nøkkelen: innhaldet på eininga er kryptert, og blir låst opp automatisk på maskiner du har godkjent.

> **Under utvikling.** Bruk ein tom USB-pinne og berre testfiler.

| Mappe | Innhald |
|---|---|
| `core/` | Felles kjerne: tilgangsfil, nøklar, gjenoppretting |
| `windows/` | TPM-nøkkel, WinFsp-montering, USB-oppdaging |
| `mac/` | Secure Enclave-nøkkel, FSKit/WebDAV-montering, USB-oppdaging |
| `app/` | Felles vindauge |
| `docs/` | Nøkkeldesign, trusselmodell og grensesnitt |

## Bygg

Krev JDK 25 og Maven 3.9 eller nyare.

```
mvn verify
```

GitHub Actions byggjer og testar på macOS (Apple silicon) og Windows. Testbygga ligg nedst på sida for kvar køyring under [Actions](../../actions). Du må vere innlogga på GitHub for å laste dei ned.

## Lisens

GNU AGPL versjon 3 eller seinare. Sjå [LICENSE](LICENSE). Filkrypteringa byggjer på [cryptofs](https://github.com/cryptomator/cryptofs) frå Cryptomator.
