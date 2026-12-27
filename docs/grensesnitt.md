# TryggUSB – grensesnitt mellom kjerne og plattform

Versjon 5, 2026-12-27. Filformat og nøkkelreglar står i `nokkeldesign.md`, og den fila gjeld ved motstrid. Endringar står i loggen nedst. **Kjelda som gjeld er Java-filene i `core/src/main/java/no/tryggusb/core/platform/`** når dei finst.

## Bygg

| Kva | Val |
|---|---|
| Byggjeverktøy | Maven (3.9 eller nyare), eitt prosjekt med modular |
| Java | JDK 25. Kravet kjem frå cryptofs 2.13.0 |
| Maven-gruppe | `no.tryggusb`, versjon `0.1.0-SNAPSHOT` |
| Pakkar | `no.tryggusb.core`, `no.tryggusb.windows`, `no.tryggusb.mac` |
| Lisens | AGPL-3.0-or-later |
| Filkryptering | `org.cryptomator:cryptofs:2.13.0` (format 8, AES-GCM) |

```
trygg-usb/
  pom.xml            foreldre-POM. Tek med windows/ og mac/ automatisk når dei har pom.xml
  docs/              felles dokumentasjon
  core/              felles kjerne (eig av kjernetråden)
  windows/           Windows-modul: artifactId tryggusb-windows
  mac/               Mac-modul: artifactId tryggusb-mac
  app/               felles vindauge og systemstatusfelt: artifactId tryggusb-app
```

`windows/pom.xml` og `mac/pom.xml` skal ha:

```xml
<parent>
  <groupId>no.tryggusb</groupId>
  <artifactId>trygg-usb</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</parent>
<dependencies>
  <dependency>
    <groupId>no.tryggusb</groupId>
    <artifactId>tryggusb-core</artifactId>
    <version>${project.version}</version>
  </dependency>
</dependencies>
```

Bygg alltid på lokal disk, ikkje rett i `/mnt/project-files` (nettverksdisk). Kopier kjeldekoden tilbake. Ikkje legg `target/` i prosjektmappa.

## Innhaldet på USB-eininga

Sjå `nokkeldesign.md` punkt 2. Plattformdelen treng ikkje lesa noko av det. Han melder berre at ein disk er kopla til, og kjernen avgjer resten.

## Det plattforma implementerer

Alt ligg i pakken `no.tryggusb.core.platform`.

### 1. Platform: inngangen

```java
public interface Platform {
    /** "windows" eller "macos". */
    String id();
    /** Nei på feil operativsystem. Skal ikkje kasta. */
    boolean isSupported();
    /** Namnet på maskina slik brukaren kjenner det. */
    String machineName();
    /** Mappe på intern disk for lokal tilstand. Aldri på USB-eininga.
     *  Windows: %LOCALAPPDATA%\TryggUSB. Mac: ~/Library/Application Support/TryggUSB */
    Path stateDirectory();
    MachineKeyProvider machineKeys();
    VolumeMounter mounter();
    UsbWatcher usbWatcher();
}
```

Registrer klassen for `java.util.ServiceLoader` i
`META-INF/services/no.tryggusb.core.platform.Platform`. Konstruktøren skal vera utan argument og ikkje kasta feil på feil operativsystem.

### 2. MachineKeyProvider og MachineKey: maskinvarenøkkelen

```java
public interface MachineKeyProvider {
    /** Er brikka til stades og brukande? Skal ikkje kasta. */
    boolean isAvailable();
    /** Forklaring til brukaren når svaret er nei. */
    String unavailableReason();
    /** Lagar ein NY nøkkel. Det er éin nøkkel per USB-eining. kid er t.d. "m.<22 teikn>". */
    MachineKey create(String kid) throws MachineKeyException;
    /** Hentar ein nøkkel laga tidlegare. keyRef er teksten frå MachineKey.keyRef(). */
    MachineKey load(String keyRef) throws MachineKeyException;
    /** Slettar nøkkelen. Ingen feil om han alt er borte. */
    void delete(String keyRef) throws MachineKeyException;
}

public interface MachineKey extends AutoCloseable {
    /** Referanse som kjernen lagrar lokalt. Windows: nøkkelnamnet. Mac: base64 av dataRepresentation. */
    String keyRef();
    /** Offentleg P-256-nøkkel. */
    ECPublicKey publicKey();
    /** SHA-256(prepend || Z || append). Z er x-koordinaten, 32 byte, big-endian, med leiande nullar. */
    byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException;
    @Override void close();
}
```

**Kvifor denne forma?** Dette er nett nøkkelavleiinga (Concat KDF) i JWE-standarden for éin 256-bits nøkkel. Difor treng ikkje rå Z å koma ut av plattformdelen.

- **Windows:** `NCryptSecretAgreement`, så `NCryptDeriveKey` med `BCRYPT_KDF_HASH`, `KDF_HASH_ALGORITHM = SHA256`, `KDF_SECRET_PREPEND` og `KDF_SECRET_APPEND`. Leverandør: `Microsoft Platform Crypto Provider`. Eksport skal vera av.
- **Mac:** `SecureEnclave.P256.KeyAgreement.PrivateKey.sharedSecretFromKeyAgreement`, så SHA-256 over dei tre delane i same Swift-kode. `dataRepresentation` er bunden til brikka og kan lagrast lokalt.
- **Aldri** fall stille tilbake til programvarenøkkel. Kast `MachineKeyException`.
- Nøkkelen må kunna hentast att etter omstart. Blir han borte, må maskina godkjennast på nytt med gjenopprettingsorda.

Sjølvtest: `no.tryggusb.core.platform.MachineKeySelfTest.run(MachineKey)` samanliknar med ein programvarenøkkel.

### 3. VolumeMounter: vis innhaldet som disk

```java
public interface VolumeMounter {
    boolean isAvailable();
    /** Forklaring til brukaren når isAvailable() er nei, t.d. «WinFsp manglar». */
    String unavailableReason();
    MountedVolume mount(MountRequest request) throws MountException;
}

/** root er rota i det opne, dekrypterte filsystemet (java.nio.file.Path frå cryptofs). */
public record MountRequest(Path root, String volumeName, String volumeId, boolean readOnly) {}

public interface MountedVolume extends AutoCloseable {
    /** T.d. E:\ eller /Volumes/TryggUSB */
    Path mountPoint();
    /** Vanleg fråkopling. Kastar MountException når filer er i bruk. */
    void unmount() throws MountException;
    /** Brukt når USB-eininga alt er borte. */
    void unmountForced() throws MountException;
    /** Kallar unmount(), så unmountForced() om det trengst. */
    @Override void close();
}
```

Kjernen lukkar cryptofs **etter** at `unmount()` er ferdig. Plattforma skal ikkje lukka `root`.

Aktuelle ferdige bibliotek på Maven Central: `org.cryptomator:fuse-nio-adapter` (WinFsp) og `org.cryptomator:fskit-nio-adapter` (FSKit). Kjernen har ikkje avhengigheit til dei.

### 4. UsbWatcher: oppdag USB-einingar

```java
public interface UsbWatcher extends AutoCloseable {
    /** Melder først alt som er tilkopla no, deretter endringar. Skal kunna kallast éin gong. */
    void start(Listener listener);
    @Override void close();

    interface Listener {
        void attached(UsbVolume volume);
        void detached(UsbVolume volume);
    }
}

/** id er stabil frå attached til detached, t.d. volum-GUID eller BSD-namn. */
public record UsbVolume(String id, Path root, String label) {}
```

- Meld berre USB-tilkopla lagring, ikkje interne diskar eller nettverksdiskar.
- Meld aldri diskane som TryggUSB sjølv har montert.
- Kall kan koma frå kva tråd som helst. Kjernen legg dei i kø.

## Det kjernen tilbyr: `no.tryggusb.core.TryggUsb`

Felles automatikk for alle plattformer: USB inn, lås opp, monter, lås att. Vindauget i `app/` brukar berre denne klassen.

```java
public final class TryggUsb implements AutoCloseable {
    TryggUsb(Platform platform);

    void start(Listener listener);          // startar USB-oppdaging og automatisk opplåsing
    List<DriveStatus> drives();

    void unlock(String volumeId, boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException;
    void lock(String volumeId, boolean force) throws TryggUsbException;
    void lockAll();                         // brukt ved dvale og avslutting
    void eject(String volumeId) throws TryggUsbException;   // låser, så trygg utløysing om plattforma kan

    PreparedRecovery prepareCreate(String volumeId) throws TryggUsbException;       // ny eining
    PreparedRecovery prepareNewRecovery(String volumeId) throws TryggUsbException;  // nye ord, med nøkkelbyte

    List<MachineInfo> enroll(String volumeId, String words) throws TryggUsbException; // legg til denne maskina. Vis lista, kall så unlock
    List<MachineInfo> machines(String volumeId) throws TryggUsbException;
    List<String> keyWords(String volumeId) throws TryggUsbException;                  // seks ord for samanlikning
    void removeMachine(String volumeId, String kid) throws TryggUsbException;         // låser, krypterer på nytt, opnar att

    void close();

    interface Listener {
        void driveChanged(DriveStatus status);
        void driveRemoved(DriveStatus status);
        default void progress(DriveStatus status, long done, long total) {}
    }
}

public interface PreparedRecovery extends AutoCloseable {
    List<String> words();                   // 24 ord
    List<Integer> confirmPositions();       // fire tal, 1–24, stigande
    void commit(List<String> confirmWords) throws TryggUsbException;  // WRONG_WORDS kan prøvast på nytt
    void close();                           // avbryt og slettar orda frå minnet
}
```

- Alle metodar med `throws TryggUsbException` kan ta tid. Kall dei aldri frå vindaugstråden.
- Lyttaren blir kalla frå bakgrunnstrådar. Bruk `SwingUtilities.invokeLater`.
- `DriveStatus.State`: `NOT_TRYGGUSB`, `UNKNOWN_MACHINE`, `LOCKED`, `BUSY`, `MOUNTED`, `NEEDS_ANSWER`, `ERROR`.
- `NEEDS_ANSWER` har `problem().code()` lik `OLDER` eller `KEY_CHANGED`. Ved `KEY_CHANGED` har `problem().change()` maskinliste og seks ord. Standardsvaret skal vera «Nei».
- `TryggUsbException.getMessage()` er på nynorsk og kan visast rett til brukaren.
- Etter `prepareCreate(...).commit(...)` blir eininga opna automatisk.

## Avgjerder etter innspel frå Mac- og Windows-tråden (v2)

1. **Nøkkelen** kjem ferdig avleidd ut av plattformdelen, aldri rå Z. Sjå `deriveSha256` over. For JWE er `prepend = 00 00 00 01` og `append = otherInfo`.
2. **Windows og Mac** implementerer begge `Platform` i Java. Mac har i tillegg nøkkelhjelparen `trygg-nokkel` i Swift, og Java-klienten til han ligg i `mac/`.
3. **Montering** høyrer til plattformdelane. Mac: FSKit, med WebDAV på 127.0.0.1 som reserve. Windows: WinFsp.
4. Protokoll B (kjernen som eigen prosess) er **stroken** i v4.

### Protokoll A: nøkkelhjelpar (`trygg-nokkel` på Mac)

Mac-modulen startar programmet. Éi JSON-linje inn på stdin gir éi JSON-linje ut på stdout, UTF-8. Programmet lever til stdin blir lukka. Logg berre til stderr, og aldri nøkkelmateriale.

```json
{"op":"info"}
{"ok":true,"available":true,"backend":"secure-enclave"}

{"op":"create","kid":"m.<22 teikn>"}
{"ok":true,"keyRef":"<tekst>","publicKey":"<base64, X9.63 ukomprimert, 65 byte>"}

{"op":"load","keyRef":"<tekst>"}
{"ok":true,"publicKey":"<base64, 65 byte>"}

{"op":"derive","keyRef":"<tekst>","peerPublicKey":"<base64, 65 byte>","prepend":"<base64>","append":"<base64>"}
{"ok":true,"key":"<base64, 32 byte = SHA-256(prepend || Z || append)>"}

{"op":"delete","keyRef":"<tekst>"}
{"ok":true}

{"ok":false,"error":"<kode>","message":"..."}
```

Base64 er vanleg base64 med utfylling.

Feilkodar: `unavailable`, `bad_request`, `key_lost`, `denied`, `internal`.

## Køyra og testa

- Kjernen er ferdig kompilert og testa. Bygg: `mvn -pl core test` med `JAVA_HOME` sett til JDK 25.
- Kommandolinje: `no.tryggusb.core.Cli`. Køyr utan argument for hjelp. `sjolvtest` prøver brikka og ryddar opp etter seg.
- `Cli.findPlatform()` finn rett `Platform` med `ServiceLoader`. Vindauget kan bruka same metoden.
- Til testar: `tryggusb-core` med `<type>test-jar</type>` og `<scope>test</scope>` har `no.tryggusb.core.testing.FakePlatform` og `SoftwareKeys`. Dei må aldri inn i programmet.
- `RecoveryWords.wordList()` gir den nynorske ordlista for autofullføring.

## Endringslogg

- v6: Gjenopprettingsorda er nynorske. `Bip39` heiter no `RecoveryWords`. `lock(…, false)`, `eject` og andre steg som låser først, prøver `unmount()` opptil fire gonger med eitt sekund mellom før dei gir `IN_USE`.
- v5: Kjernen med `TryggUsb` og `Cli` er på plass.
- v4: `TryggUsb` er den felles klassen for vindauget. Protokoll B er stroken. `PlatformExtras` og modulen `app/` er med. `Platform.id()` på Mac er `macos`.
- v3: Tilpassa `nokkeldesign.md`. **Éin maskinnøkkel per USB-eining**: `create`, `load` og `delete` i staden for `loadOrCreate`. Oppretting og ny gjenoppretting skjer i to steg med kontroll av fire ord.
- v2: Nøkkelhjelpar, `serve`-protokoll og WebDAV i kjernen. `isSupported()` i `Platform`.
- v1: første versjon.
