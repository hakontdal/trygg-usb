# Trusselmodell for TryggUSB

Status: utkast til versjon 1. Ikkje vurdert av ein ekstern fagperson.

TryggUSB vernar innhaldet på ei USB-eining som er låst eller fråkopla. Det vernar ikkje mot ei godkjend maskin som er kompromittert.

## Kva som skal vernast

| Verdi | Vern |
|---|---|
| Innhaldet i filene | Løynd, og endringar blir oppdaga |
| Fil- og mappenamn | Løynde |
| Hovudnøkkelen | Finst ope berre i minnet på ei godkjend maskin |
| Maskinnøkkelen | Forlèt aldri Secure Enclave eller TPM |
| Gjenopprettingsnøkkelen | Finst berre på papir etter oppsettet |

## Kva vi stolar på

- Operativsystemet, brukarkontoen og maskinbrikka på godkjende maskiner.
- Cryptomator-biblioteka, WinFsp, FSKit og Java.
- At brukaren tek vare på gjenopprettingsnøkkelen og har eigen reservekopi.

## Angriparar og resultat

### Utan godkjend maskin

| Angrep | Resultat |
|---|---|
| Stel eller klonar USB-eininga | Får ikkje lesa filer eller namn |
| Endrar ei kryptert fil | Blir oppdaga når blokka blir lesen |
| Endrar tilgangsfila | Blir avvist |
| Legg tilbake ei eldre tilgangsfil | Blir oppdaga av maskiner som har sett ei nyare |
| Legg tilbake ei eldre utgåve av ei datafil | **Blir ikkje oppdaga** |
| Byter om innhaldet i to filer | **Blir ikkje oppdaga** |
| Legg inn ei falsk `.bak` som får ei maskin til å tru at ho er fjerna | Maskina blir stengd ute, men ingen data lek. Gjenoppretting må då kunna bruka hovudfila |
| Slettar eller øydelegg filer | Kan ikkje hindrast. Reservekopi er vernet |
| Tel filer og ser på storleik og tid | Kan ikkje hindrast |
| Legg skadeprogram i den opne delen av eininga | Kan ikkje hindrast. TryggUSB køyrer aldri noko frå eininga |

### Tidlegare godkjend maskin

| Angrep | Resultat |
|---|---|
| Opnar eininga etter fjerning | Får ikkje tilgang til den nye vaulten |
| Les restar av gamle filer i flashminnet | Mogleg med spesialverktøy. Bruk ny eining om det er viktig |
| Bruker ein kopi ho tok før fjerninga | Kan ikkje hindrast |
| Lagar ei falsk tilgangsfil med ny nøkkel | Stoppar ved spørsmålet i punkt 9.3 i nøkkeldesignet, dersom brukaren svarar rett |

### Tilgang til ei godkjend maskin

| Angrep | Resultat |
|---|---|
| Maskin og USB-eining blir stolne saman, maskina er låst | Vernet er innlogginga og diskkrypteringa på maskina |
| Same, men maskina er open | Full tilgang |
| Skadeprogram under same brukarkonto | Kan lesa opne filer og truleg bruka maskinnøkkelen |
| Administrator på maskina | Kan lesa opne filer og minnet |
| Annan vanleg brukar på maskina | Skal ikkje få tilgang. Må testast for monteringa på begge plattformer |

På ei maskin som arbeidsgivar styrer, må ein rekna med at administratorar og tryggleiksprogram kan sjå filer medan dei er opne.

## Lekkasjar utanfor TryggUSB

- Program lagar mellombelse filer, førehandsvisingar og søkeindeks på den interne disken.
- Hovudnøkkelen og filinnhald kan hamna i vekselfil eller dvalefil.
- Slå difor på FileVault eller BitLocker på alle godkjende maskiner.
- Filer som låg ukrypterte på eininga før, kan finnast att i flashminnet.

## Krav til koden

1. Loggar og feilmeldingar MÅ ikkje innehalda nøklar, gjenopprettingsord, filnamn frå vaulten eller innhald.
2. Alt som blir lese frå USB-eininga, er upåliteleg inndata. Kontroller storleik, type og lengd før bruk.
3. Stiar frå tilgangsfila MÅ passa det faste mønsteret. Ikkje følg symbolske lenkjer ut av `TryggUSB/`.
4. Namn på maskiner og diskar frå eininga MÅ visast som rein tekst.
5. Hjelpeprogram MÅ startast med full sti, aldri frå USB-eininga eller gjeldande mappe.
6. Nøklar MÅ ikkje sendast til hjelpeprogram som kommandolinjeargument, fordi andre prosessar kan lesa dei.
7. Eit lokalt grensesnitt mellom prosessar MÅ berre vera ope for same brukarkonto.
8. Programmet MÅ ikkje opna nettverkstilkoplingar.
9. Versjonar av bibliotek MÅ vera låste.

## Før reelle data

- Nøkkelprøva er bestått på ekte TPM og Secure Enclave.
- Alle testane i punkt 12 i nøkkeldesignet er bestått.
- Straumbrot er testa med ekte USB-einingar.
- Ein ekstern fagperson har vurdert nøkkeldesignet og koden.
