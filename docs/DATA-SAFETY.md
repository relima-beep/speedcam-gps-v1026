# Data safety-formuläret – svar grundade i koden (v10.40)

> Play definierar "samlas in" (collected) som att data skickas från
> enheten, och "delas" (shared) som att den lämnas till tredje part.
> Svaren nedan utgår från kodgenomgång av v10.40. Play Consoles
> formulär ändras ibland – stäm av mot de exakta frågorna när du
> fyller i, och svara aldrig "ingen data" rakt av: position skickas
> faktiskt till Overpass.

## Översiktssvar

- **Samlar appen in eller delar användardata?** Ja (position, se
  nedan).
- **Krypteras data under överföring?** Ja – Overpass-anropen går
  över HTTPS, `usesCleartextTraffic=false`.
- **Kan användare begära radering?** Det finns inget konto och
  ingen serverdata hos utvecklaren; data raderas på enheten
  (filmer/telemetri/avinstallation). Ange kontakt-e-post för frågor.
  Prenumeration hanteras i Google Play.
- **Följer appen Play Families-policy?** Appen riktar sig inte till
  barn; målgrupp vuxna (18+ eller 13+ enligt vad du väljer i
  formuläret – välj inte barnåldrar).

## Datatyper

### Plats – exakt position (Precise location)
- **Samlas in:** Ja. **Delas:** Ja.
- **Varför:** appfunktionalitet – vägminikarta, hastighetsgräns och
  fartkameror hämtas från OpenStreetMap/Overpass
  (`overpass-api.de`, reserv `overpass.kumi.systems`,
  `overpass.private.coffee`) med aktuell latitud/longitud i frågan,
  återhållsamt (vid förflyttning/tidsintervall). Fartkamerafrågorna
  kan stängas av i inställningarna; minikarta/hastighetsgräns
  frågar när platsbehörighet getts och position finns.
- **Obligatorisk/valfri:** Valfri i den meningen att användaren kan
  neka platsbehörighet – då skickas ingen position, men hastighet,
  rutt och varningar fungerar inte. (Om formuläret frågar om data
  krävs för appens kärnfunktion, förklara i fritext att den krävs
  för GPS-funktionerna.)
- **Ephemeral (behandlas bara tillfälligt)?** Svara **nej** om du
  inte kan garantera Overpass-servrarnas loggning – appen sparar
  inte frågorna hos utvecklaren, men tredje parts loggar styrs av
  dem. Ärligt nej är säkrare än ett obevisat ja.

### Foton och video / Ljud (Photos and videos, Audio)
- **Samlas in:** Nej. **Delas:** Nej.
- Inspelningar sparas bara lokalt (`Movies/SpeedCamGPS`) och
  lämnar enheten endast om användaren själv delar dem via
  Androids delningsmeny. Det är användarinitierad delning, inte
  insamling av appen.

### Filer och dokument / Appaktivitet / Enhets-ID:n
- **Samlas in:** Nej. Telemetri-CSV och bevisklipp sparas lokalt
  (`Download/SpeedCamGPS`). Ingen analytics, inga reklam-ID:n,
  inga kraschrapporterings-SDK:er i appen.

### Ekonomisk info / Köphistorik (Purchase history)
- Prenumerationen köps och hanteras av **Google Play**; appen tar
  emot köpstatus via Play Billing och cachar den lokalt
  (`pro_entitlement`). Kortuppgifter når aldrig appen/utvecklaren.
- Om formuläret kräver deklaration av köphistorik för
  prenumerationer: deklarera **Köphistorik – samlas in, delas med
  Google Play för appfunktionalitet/kontohantering**, eftersom Play
  behandlar köpet. Kontrollera Consoles aktuella vägledning för
  Billing innan du skickar in – det här är den punkt där Googles
  egen hantering oftast missförstås.

### Personuppgifter (namn, e-post, konto)
- **Samlas in:** Nej. Inga konton, ingen inloggning i appen.

## Behörigheter (till deklarationer i Console)

| Behörighet | Varför |
|---|---|
| CAMERA | Dashcam-video |
| RECORD_AUDIO | Ljud i inspelningen |
| ACCESS_FINE/COARSE_LOCATION | Hastighet, rutt, HUD, varningar. **Ingen bakgrundsplats.** |
| FOREGROUND_SERVICE + _CAMERA/_MICROPHONE/_LOCATION | Synlig notis och processprioritet medan inspelning/vakt pågår, startas från förgrund av användaren |
| POST_NOTIFICATIONS | Den synliga inspelningsnotisen |
| INTERNET | Overpass-frågor + Play Billing |

Ingen `ACCESS_BACKGROUND_LOCATION`, inget exakt alarm, ingen
overlay, inget batterioptimeringsundantag, ingen
`MANAGE_EXTERNAL_STORAGE` i manifestet (v10.40-granskat).
