# v10.51-moln (versionCode 58)

Molnvalvet (cloud evidence vault), Pro-funktionen som skiljer
SpeedCam GPS från konkurrenterna: låsta bevisklipp laddas upp
privat till molnet och kan återställas om telefonen försvinner.

## Nytt

- **Molnvalv (Pro, av som standard):** bevisklipp (film + rapport +
  telemetri) köas automatiskt efter skapande och laddas upp till
  användarens privata Supabase-utrymme. Manuell uppladdning av låst
  klipp finns i filmens meny.
- **Konto:** e-post + lösenord (Supabase Auth), skapa konto/logga
  in/logga ut i Inställningar → Molnvalv.
- **Kö med omförsök:** beständig kö som överlever omstart, backoff
  1/5/15/60 min, max 5 försök. Slutgiltigt fel ger popup med orsak.
- **Nätverk:** Wi-Fi som standard, mobildata valbart.
- **Verifiering:** SHA-256 före uppladdning, jämförs mot servern
  efteråt och vid nedladdning. "☁ uppladdat" först efter verifiering.
- **Status per klipp** i filmlistan: ☁ uppladdat / laddar upp /
  väntar på uppladdning / uppladdning misslyckades.
- **Retention 90 dagar** med automatisk städning vid synk.
- **Återställning:** Mina molnklipp → nedladdning till
  `Download/SpeedCamGPS/Molnvalv` med kontrollsummeverifiering.
- **GDPR:** ta bort enskilt klipp ur molnet, eller radera konto och
  all molndata direkt i appen.
- **Backend färdig i repot:** `docs/CLOUD.md` (setup-steg),
  `docs/cloud/supabase-setup.sql` (privat bucket + RLS),
  `docs/cloud/delete-account.ts` (Edge Function). Inga hemligheter
  i repot; servern aktiveras när Oleg skapat Supabase-projektet och
  URL + anon-nyckel byggs in. Tills dess säger appen ärligt
  "Inte aktiverat ännu" och ingenting lämnar telefonen.
- Integritetspolicy och Data safety-underlag uppdaterade för molnet.
- 45 nya strängar på alla 16 språk.

## Tester

14 nya enhetstester för kö/omförsök/nätverk/retention/verifiering/
persistens. Hela sviten grön lokalt.
