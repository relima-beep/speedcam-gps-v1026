# Molnvalvet – cloud evidence vault (v10.51, Pro)

Låsta bevisklipp (film + rapport + telemetri) laddas upp automatiskt
till ett privat molnutrymme per användare, sparas i 90 dagar och kan
återställas om telefonen försvinner. Det är Pro-funktionen som
skiljer SpeedCam GPS från konkurrenterna: **en film, båda kamerorna,
bevisklipp med SHA-256 – automatiskt i molnet.**

Allt är **av som standard**. Utan konfigurerad server, inloggning
och påslagen inställning lämnar ingenting telefonen och appen
fungerar exakt som förut.

## Backend-val: Supabase

Varför Supabase framför Cloudflare R2/Firebase:

- **Auth + privat lagring + metadata i ett konto.** R2 kräver en
  egen worker för signerade URL:er och separat auth; Firebase binder
  hårdare till Googles ekosystem och prissättning.
- **Radnivå-säkerhet (RLS):** varje användare når bara sin egen mapp
  (`<user-id>/...`) och sina egna metadata-rader. Anon-nyckeln i
  appen är publik per design – skyddet är policyn, inte nyckeln.
- **Pris:** gratisnivån räcker bara för testfasen: 1 GB lagring
  totalt, **max 50 MB per fil** (ett 1-minuts bevisklipp kan vara
  större – testa med ett kort klipp), 5 GB utgående trafik och
  projektet **pausas efter en veckas inaktivitet**. Pro-planen
  (~25 USD/månad) ger 100 GB lagring, stora filer och ingen paus –
  den behövs innan riktiga användare släpps in, annars slutar
  molnvalvet fungera tyst när gränserna nås.
  Räkneexempel från tidigare: 200 betalande × ~2 GB = 400 GB kräver
  extra lagring (~0,021 USD/GB/månad över inkluderat) – fortfarande
  småpengar mot 200 × 49 kr/månad. Bara låsta bevisklipp laddas upp,
  aldrig all inspelning, och retention är 90 dagar.
- **EU-region** kan väljas vid projektstart (t.ex. Frankfurt) för
  GDPR-läget.

## Vad Oleg gör en gång (~10 minuter)

1. Skapa konto på supabase.com och ett nytt projekt.
   - Region: **EU (Frankfurt)** rekommenderas.
   - Spara databaslösenordet säkert (behövs sällan).
2. **SQL Editor** → klistra in hela `docs/cloud/supabase-setup.sql`
   → **Run**. Det skapar den privata bucketen `evidence`,
   metadata-tabellen `cloud_clips` och alla RLS-policies.
3. **Edge Functions** → New function → namn exakt `delete-account`
   → klistra in hela `docs/cloud/delete-account.ts` → **Deploy**.
   (Krävs för GDPR-kontoradering inifrån appen.)
4. **Authentication → Providers → Email:** se till att e-post är på.
   Valfritt: stäng av "Confirm email" för smidigare första inloggning
   (appen hanterar båda).
5. **Project Settings → API:** kopiera **Project URL** och
   **anon public**-nyckeln. Ge dem till Juno så byggs de in i appen
   (`CloudVault.BUILT_IN_SERVER_URL` / `BUILT_IN_ANON_KEY`), eller
   klistra in dem själv i appen under Inställningar → Molnvalv →
   Avancerat för att testa direkt. **Service-role-nyckeln ska aldrig
   in i appen eller repot.**
6. Testa: Pro på → Inställningar → Molnvalv → skapa konto → lås ett
   **kort** klipp (under 50 MB på gratisnivån), skapa bevisklipp →
   filmlistan visar ☁ väntar → ☁ uppladdat.

När URL + anon-nyckel är inbyggda behöver användarna bara skapa
konto/logga in i appen – ingen konfiguration per användare.

## Så fungerar det i appen

- **Auto-uppladdning:** när ett bevisklipp skapats köas film, rapport
  och telemetri automatiskt (om molnet är på, Pro aktivt, inloggad).
  Manuell uppladdning av ett låst klipp finns i filmens meny.
- **Nätverk:** Wi-Fi som standard; mobildata kan slås på i
  inställningarna. Kön körs vid appstart/förgrund och efter köning.
- **Kö med omförsök:** kön sparas beständigt och överlever omstart.
  Backoff 1/5/15/60 min, max 5 försök – slutgiltigt fel ger popup
  med orsak och ☁-märkning i filmlistan, aldrig tyst.
- **Verifiering:** SHA-256 räknas före uppladdning, lagras i metadata
  och jämförs mot servern efteråt; nedladdning verifieras likadant.
  "Uppladdat" sätts först efter verifiering.
- **Status per klipp** i filmlistan: ☁ uppladdat / laddar upp /
  väntar / misslyckades.
- **Retention 90 dagar:** utgångsdatum sätts vid uppladdning; appen
  städar utgångna klipp vid synk, och SQL-funktionen
  `purge_expired_cloud_clips()` kan schemaläggas server-side.
- **Återställning:** Inställningar → Molnvalv → Mina molnklipp →
  tryck på klipp → laddas ner till `Download/SpeedCamGPS/Molnvalv`
  med SHA-256-kontroll.
- **Radering/GDPR:** enskilt klipp kan tas bort ur molnet i filmens
  meny. "Radera mitt konto och all molndata" raderar alla objekt,
  metadata och auth-kontot (via Edge Functionen). Lokala filer rörs
  aldrig.

## Ärliga gränser

- Uppladdning sker när appen är i förgrunden eller vid nästa
  appstart – ingen bakgrundsuppladdning med släckt skärm ännu
  (WorkManager är nästa steg om det behövs).
- Stora filer (4K) kan ta tid; Wi-Fi-standard skyddar mobildata.
- Molnet är inte aktiverat förrän Oleg gjort stegen ovan – appen
  säger "Inte aktiverat ännu" tills dess, och Pro-skärmen lovar
  funktionen först när servern är kopplad. **Aktivera servern innan
  publicering, eller ta bort molnraden från Pro-skärmen/butikstexten
  tills den är live.**
- Integritetspolicy och Data safety är uppdaterade för molnet
  (docs/PRIVACY-POLICY.md, docs/DATA-SAFETY.md) – de måste stämma
  med den faktiska aktiveringen vid publicering.
