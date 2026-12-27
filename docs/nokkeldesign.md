# Nøkkeldesign for TryggUSB, format 1

Status: utkast til versjon 1. Ikkje vurdert av ein ekstern fagperson. Bruk berre testdata.

«MÅ» er krav. «BØR» kan fråvikast med ei skriftleg grunngjeving. Metodegrensesnittet i koden høyrer til `grensesnitt.md`.

## 1. Kort om modellen

- Kvar USB-eining har éin tilfeldig **hovudnøkkel** på 64 byte. Det er Cryptomator sin `Masterkey`.
- Hovudnøkkelen ligg i **tilgangsfila**, ei JWE-fil (RFC 7516) med éin mottakar per maskin og éin for gjenoppretting.
- Kvar maskin har eit eige P-256-nøkkelpar **per USB-eining**. Den private delen ligg i Secure Enclave eller TPM.
- Gjenopprettingsnøkkelen er òg eit P-256-nøkkelpar. Den private delen finst berre på papir.

Tilgangsfila låner reglar frå Unified Vault Format (UVF), men er ikkje UVF. Filene er i Cryptomator sitt vault-format 8.

## 2. Filer på USB-eininga

```text
TryggUSB/
  access.tryggusb        tilgangsfila
  access.tryggusb.bak    same innhald i normal tilstand
  vault-<16 hex>/        Cryptomator-vault, format 8
    vault.cryptomator
    d/
```

- `vault.cryptomator` MÅ ha nøkkel-ID `tryggusb:tilgang` og chifferval `SIV_GCM`.
- Finst berre `.bak`-fila, er eininga framleis ei TryggUSB-eining.
- Filer utanfor `TryggUSB/` er vanlege, opne filer. Programmet MÅ ikkje røra dei.

## 3. Tilgangsfila

JWE med *General JSON Serialization*. Maks 256 KiB og 64 mottakarar. Større filer MÅ avvisast før dei blir tolka.

### 3.1 Verna header

```json
{"enc":"A256GCM","cty":"json","crit":["tryggusb.v"],"tryggusb.v":1}
```

`tryggusb.v` MÅ vera `1`. `zip` MÅ ikkje finnast. Ukjend verdi i `crit` MÅ gi avvising.

### 3.2 Mottakar

```json
{"header":{"alg":"ECDH-ES+A256KW","kid":"m.<22 teikn>","epk":{"kty":"EC","crv":"P-256","x":"…","y":"…"}},"encrypted_key":"…"}
```

- `kid` er `m.` (maskin) eller `r.` (gjenoppretting) pluss 16 tilfeldige byte i base64url utan utfylling.
- `epk` MÅ vera ny for kvar mottakar og kvar skriving.
- `apu` og `apv` blir ikkje brukte og MÅ gi avvising dersom dei finst.
- Offentlege nøklar til mottakarane MÅ ikkje stå i headeren. Den som kjenner dei, kan laga ei tilgangsfil som ser ekte ut.

### 3.3 Kryptert innhald

```json
{
  "v": 1,
  "stickId": "<16 byte>",
  "gen": 7,
  "current": {"dir": "vault-<16 hex>", "masterkey": "<64 byte>", "keyId": "<32 byte>"},
  "next": null,
  "trash": [],
  "recipients": [
    {"kid": "m.…", "type": "machine", "name": "MacBook", "platform": "macos",
     "addedAt": "2026-12-27T15:30:00Z", "jwk": {"kty": "EC", "crv": "P-256", "x": "…", "y": "…"}},
    {"kid": "r.…", "type": "recovery", "name": "Gjenoppretting", "platform": null,
     "addedAt": "2026-12-27T15:30:00Z", "jwk": {"…": "…"}}
  ]
}
```

| Felt | Tyding |
|---|---|
| Byteverdiar | Base64url utan utfylling |
| `gen` | Teljar som aukar med 1 for kvar endring. Startar på 1. Maks 2^53 − 1 |
| `keyId` | `HMAC-SHA256(nøkkel = masterkey, data = ASCII "TryggUSB keyId v1")` |
| `next` | Berre sett under nøkkelbyte. Same form som `current` |
| `trash` | Mapper som kan slettast etter fullført nøkkelbyte |
| `dir` | MÅ passa `^vault-[0-9a-f]{16}$`. Dei 8 bytane er tilfeldige |
| `name` | 1–64 teikn. Styreteikn MÅ avvisast |

## 4. Nøkkelutrekning mot maskinbrikka

JWE brukar Concat KDF (RFC 7518, punkt 4.6.2). Når resultatet er 256 bit, blir det nøyaktig éin SHA-256-runde:

```text
KEK = SHA-256( 00000001 || Z || OtherInfo )

OtherInfo =
    0000000E || "ECDH-ES+A256KW"     (14 byte ASCII)
    00000000                          (tom apu)
    00000000                          (tom apv)
    00000100                          (256 bit)
```

`Z` er x-koordinaten frå ECDH, alltid 32 byte med leiande nullar.

**Dette gjer Windows enklare.** TPM-laget treng ikkje levera rå `Z`. `NCryptDeriveKey` med `BCRYPT_KDF_HASH`, SHA-256, `KDF_SECRET_PREPEND` = `00000001` og `KDF_SECRET_APPEND` = `OtherInfo` gir `KEK` direkte. I .NET heiter dei `SecretPrepend` og `SecretAppend`. At TPM-leverandøren til Microsoft godtek dette, er ikkje stadfesta på ekte maskinvare enno.

Plattformlaget treng difor berre desse operasjonane:

| Operasjon | Inn | Ut |
|---|---|---|
| Lag nøkkel | `kid` | `keyRef`, offentleg nøkkel |
| Hent nøkkel | `keyRef` | nøkkel |
| Rekn ut KEK | `epk`, `00000001`, `OtherInfo` | 32 byte |
| Slett nøkkel | `keyRef` | – |

Metodane står i `grensesnitt.md`.

Krav:

1. Kjernen MÅ kontrollera at `epk` og alle `jwk` er gyldige punkt på P-256 før dei går til brikka.
2. `KEK` pakkar ut innhaldsnøkkelen med AES Key Wrap (RFC 3394). Innhaldsnøkkelen opnar JWE-en med A256GCM.
3. Alle feil i trinna over MÅ gi same melding utetter: «Denne maskina kan ikkje opna eininga».

### Lagring av maskinnøkkelen

| | Mac | Windows |
|---|---|---|
| Plassering | `SecureEnclave.P256.KeyAgreement.PrivateKey` | Namngitt nøkkel i `Microsoft Platform Crypto Provider`, brukarnivå |
| Referanse | `dataRepresentation`, helst i nøkkelringen | Nøkkelnamn: `TryggUSB.` + `kid` |
| Tilgang | `WhenUnlockedThisDeviceOnly` | `ExportPolicy = None` |

Manglar brikka, MÅ programmet stoppa med ei klar feilmelding. Det MÅ ikkje gå stilt over til ein programvarenøkkel. Ein programvarenøkkel til automatiske testar er greitt, men berre i testkoden.

**Éin nøkkel per eining** gjer at ei fjerna maskin ikkje kjenner dei offentlege nøklane på andre einingar. Når ei eining blir gløymd på maskina, blir berre den eine nøkkelen sletta.

## 5. Lokal hugseliste

Kvar maskin lagrar dette per `stickId` i brukarprofilen, aldri på USB-eininga:

```json
{"stickId":"…","kid":"m.…","keyRef":"…","gen":7,"keyId":"…","pendingKeyId":null}
```

`pendingKeyId` er `keyId` for eit nøkkelbyte denne maskina sjølv held på med, elles `null`. Maskina MÅ lagra `next.keyId` her rett før ho skriv tilgangsfila i steg 6 i punkt 9.1, og setja feltet til `null` når den lokale lista er oppdatert. Går straumen imellom, kjenner maskina att sitt eige byte.

Lista er ikkje løynd, men berre brukarkontoen skal kunna skriva til henne.

## 6. Opplåsing

1. Les begge tilgangsfilene. Finn mottakaren der `kid` står i den lokale lista.
2. Opna dei filene som let seg opna. Vel den med høgast `gen`.
   - Er `.bak` ei velforma tilgangsfil utan `kid` for denne maskina, medan hovudfila framleis har han, er maskina truleg fjerna. `.bak` blir alltid skriven først. Maskina MÅ då ikkje bruka eller skriva til hovudfila, for det kan oppheva fjerninga.
   - Maskina kan ikkje kontrollera at ei slik `.bak` er ekte. Ho MÅ difor ikkje sletta maskinnøkkelen eller den lokale lista. Meldinga skal vera: «Denne maskina ser ut til å vera fjerna. Bruk gjenopprettingsnøkkelen dersom det er feil.»
3. Kontroller innhaldet:
   - `v` er 1, og alle felt har rett type og lengd.
   - Kvar `kid` er unik, og mottakarane i headeren er dei same som i `recipients`.
   - Det finst nøyaktig éin mottakar av typen `recovery`.
   - `keyId` stemmer med `masterkey`, òg for `next`.
4. Samanlikn med den lokale lista:

| Funn | Handling |
|---|---|
| Ulik `stickId` | Avvis |
| Same `keyId`, `gen` lik eller høgare | Lås opp |
| `gen` lågare enn før | Åtvar: «Tilgangsfila er eldre enn sist.» Tilby berre lesing |
| Ny `keyId` som er nøyaktig lik `pendingKeyId`, `gen` høgare | Lås opp utan å spørja |
| Annan ny `keyId`, `gen` høgare | Stopp og spør, sjå punkt 9.3 |
| Ny `keyId`, `gen` lik | Avvis |

5. Er `next` sett, MÅ nøkkelbytet fullførast eller startast på nytt før montering.
6. Gi `masterkey` til cryptofs. Biblioteket kontrollerer signaturen på `vault.cryptomator`.
7. Oppdater `gen` og `keyId` lokalt. Er dei to filene ulike, skriv den nyaste over den andre.
8. Overskriv `KEK`, innhaldsnøkkel og mellomlager med nullar så snart dei er brukte.

## 7. Skriving av tilgangsfila

exFAT har ikkje journal, så straumbrot midt i ei skriving er normalt å rekna med. Difor finst det to filer.

1. Skriv berre ut frå ei fil som er lesen og godkjend etter punkt 6.
2. Auk `gen` med 1. Lag ny innhaldsnøkkel, ny IV og ny `epk` per mottakar.
3. Hent offentlege nøklar berre frå det krypterte feltet `recipients`, aldri frå headeren.
4. Er hovudfila øydelagd eller eldre enn `.bak`, reparer henne frå `.bak` først.
5. Skriv til `.bak`. Tving data til disk, les attende og kontroller.
6. Først når det er i orden, skriv same innhald til hovudfila på same måten.
7. Oppdater den lokale lista til slutt.

Feilar steg 5, MÅ hovudfila stå urørt. Då finst det alltid minst éi gyldig fil.

## 8. Oppretting og ny maskin

### 8.1 Ny USB-eining

1. Lag `stickId`, hovudnøkkel, maskinnøkkel og gjenopprettingsnøkkel med ein kryptografisk tilfeldig generator.
2. Vis gjenopprettingsnøkkelen, og kontroller at brukaren har teke vare på han (punkt 10).
3. Lag `vault-<16 hex>/`, og skriv tilgangsfila som `gen` 1.

Avbryt brukaren før steg 3, MÅ det ikkje liggja att noko på eininga, og maskinnøkkelen MÅ slettast.

### 8.2 Godkjenna med gjenopprettingsnøkkelen (versjon 1)

1. Brukaren skriv inn dei 24 orda på den nye maskina.
2. Programmet opnar tilgangsfila med `r.`-mottakaren og kontrollerer henne som i punkt 6, steg 3.
3. Den nye maskina lagar ein eigen nøkkel for denne eininga, legg seg til i `recipients` og skriv fila.
4. Den lokale lista blir oppretta. Orda blir fjerna frå skjerm og minne.

Den nye maskina har ingen tidlegare versjon å samanlikna med. Vis difor maskinlista, slik at brukaren kan sjå om ho verkar rett.

### 8.3 Godkjenna frå ei gammal maskin (etter versjon 1)

Denne flyten er ikkje klar til koding. Han treng eit eige nøkkelpar per eining for førespurnader, slik at den nye maskina kan kryptera den offentlege nøkkelen sin. Brukaren samanliknar seks ord på begge skjermane. Ein kort talkode held ikkje, fordi ein angripar kan prøva seg fram til ein nøkkel med same kode.

## 9. Fjerna ei maskin

Ei fjerna maskin kan ha kopiert hovudnøkkelen. Å stryka henne frå lista er difor ikkje nok. Fjerning MÅ byta hovudnøkkel og kryptera alle filer på nytt.

### 9.1 Framgangsmåte

1. Lås volumet for andre program. Kontroller at det er ledig plass til ein full kopi pluss 5 % og 64 MiB. Er det ikkje det, stopp utan å endra noko.
2. Lag ny hovudnøkkel og nytt tilfeldig mappenamn.
3. Skriv tilgangsfila med `next` sett og den fjerna maskina teken ut av `recipients`.
4. Kopier alle filer frå gammal til ny vault. Ta med tidsstempel. Ikkje følg symbolske lenkjer.
5. Les den nye kopien attende, og samanlikn SHA-256 for kvar fil. Samanlikn òg talet på filer og mapper.
6. Skriv tilgangsfila med `current` = `next`, `next` = `null` og gammal mappe i `trash`.
7. Slett mappene i `trash`, og skriv tilgangsfila med tom `trash`.

Programmet MÅ berre sletta mapper som står i `trash`, som passar mønsteret i punkt 3.3, og som ikkje er `current` eller `next`.

### 9.2 Avbrot

| Tilstand ved neste opplåsing | Handling |
|---|---|
| `next` er sett | Slett den halvferdige `next`-mappa, og start frå steg 4 |
| `trash` har innhald | Fullfør slettinga |

Den gamle vaulten er urørt til steg 7. Eit avbrot kan difor ikkje øydeleggja den einaste gode kopien.

### 9.3 Dei andre maskinene

Ved neste bruk ser dei andre maskinene ein ny `keyId`. Ein som er fjerna, kjenner dei offentlege nøklane og kan laga ei falsk fil med nettopp dette kjenneteiknet. Programmet MÅ difor spørja:

> Hovudnøkkelen på denne USB-eininga er bytt. Har du fjerna ei maskin eller laga ny gjenopprettingsnøkkel?

Vis maskinlista og dei seks orda som svarar til `keyId`. Maskina som gjorde bytet, viser dei same orda. Standardvalet MÅ vera «Nei», og nei betyr at ingenting blir opna eller skrive.

Orda er dei første 66 bitane av `keyId`, 11 bit per ord, frå den nynorske ordlista i punkt 10.1.

### 9.4 Avgrensing

Sletta filer kan liggja att i flashminnet. Den fjerna maskina har framleis den gamle nøkkelen og kan i teorien lesa slike restar med spesialverktøy. Er dette viktig, bruk ei ny USB-eining.

## 10. Gjenopprettingsnøkkel

- Lag eit vanleg P-256-nøkkelpar. Kod den private verdien, 32 byte med leiande nullar, som 24 ord med same koding som BIP-39: 11 bit per ord og 8 bit SHA-256-kontrollsum. Orda kjem frå den nynorske lista i punkt 10.1.
- Bruk BIP-39 berre som koding. PBKDF2-steget i standarden skal ikkje brukast.
- Ved innlesing: gjer teksten om til Unicode NFC, og godta store og små bokstavar og ekstra mellomrom. Godta òg `a` for æ og å, og `o` for ø. Seia frå kva ord som er ukjent. Kontroller at verdien er mellom 1 og n − 1.
- Brukaren MÅ skriva inn fire tilfeldig valde ord før oppsettet kan fullførast.
- Orda MÅ ikkje loggast, lagrast eller leggjast automatisk på utklippstavla.
- Skriv på utskrifta at orda høyrer til TryggUSB og ikkje er ei kryptolommebok.

### 10.1 Ordlista

Alle plattformer MÅ bruka fila `docs/ordliste/ordliste-nn.txt`. Kjernen har ein identisk kopi.

- 2048 nynorske ord, eitt per linje, UTF-8 (NFC), linjeskift LF, også etter siste ord.
- Ordet på linje 1 har verdien 0. Ordet på linje 2048 har verdien 2047.
- Dei fire første bokstavane er ulike for alle orda, også når æ og å blir lesne som `a`, og ø som `o`. For ord på tre bokstavar gjeld heile ordet.
- Lista MÅ aldri endrast. Då sluttar orda folk har skrive ned, å verka. Ei ny liste krev eit nytt val i programmet, og den gamle må framleis kunna lesast.

SHA-256 av fila:

```
38956a01f54431d2de11a8a82b423ff206098c27678b8dcb8264ddc88de2a5f4
```

Styrken er den same som med den engelske lista: 256 bit nøkkel og 8 bit kontrollsum i 24 ord. Ordlista er ikkje hemmeleg. Ho er ikkje ei standardliste, så orda kan ikkje brukast i andre program.

Tilgangsfila inneheld aldri orda. Byte av ordliste endrar difor ikkje filformatet.

Er orda på avvegar, MÅ gjenopprettingsnøkkelen bytast på same måte som ved fjerning av ei maskin.

Går straumen mellom skrivinga av `.bak` og hovudfila under eit slikt byte, opnar dei gamle orda framleis hovudfila. Det varer til ei godkjend maskin har låst opp eininga éin gong og fullført bytet. Programmet MÅ difor seia frå at bytet ikkje er ferdig før begge filene er skrivne og kontrollerte.

Ved gjenoppretting: prøv begge filene, og bruk den nyaste gyldige som orda opnar. Reparer den andre ved neste skriving. Ei falsk `.bak` skal ikkje kunna stengja brukaren ute.

| Tap | Følgje |
|---|---|
| Éi av fleire maskiner | Fjern henne frå ei anna maskin |
| Alle maskiner | Bruk dei 24 orda på ei ny maskin, og fjern dei gamle |
| Orda, men ikkje maskinene | Lag nye ord frå ei godkjend maskin, med nøkkelbyte |
| Alle maskiner og orda | Data er tapte |
| TPM nullstilt eller Mac-en sletta | Maskina er som ny. Bruk orda |

## 11. Låsing

- Lås ved utløysing, fråkopling, utlogging og avslutting.
- Ved vanleg låsing: tøm skrivingar først, kopla frå disken, og overskriv deretter hovudnøkkelen.
- Ved brå fråkopling: overskriv nøkkelen straks, og sei frå kva filer som kan vera uferdige.
- Dvale: lås som standard. Skjermlås: lat stå open som standard, med val om å låsa.

Java kan ha laga kopiar av nøklar i minnet som ikkje kan overskrivast. Det MÅ stå i brukarrettleiinga.

## 12. Testar kjernen må ha

1. Testvektorane i `testvektorar/tilgang-v1.json` let seg opna, og KEK er rett.
2. Éin endra bit kvar stad i fila gir avvising.
3. Kvar rad i tabellen i punkt 6 har ein test.
4. Avbrot etter kvart steg i punkt 7 og 9.1 gir ei eining som framleis kan opnast.
5. Ei fjerna maskin kan ikkje opna den nye tilgangsfila.
6. Punkt utanfor kurva blir avviste før plattformlaget blir kalla.
7. `Z` med leiande null gir rett KEK.
