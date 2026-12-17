# v10.48-pipfix3 (versionCode 55)

Olegs telefontest av v10.47: popupen visade exakt fel –
"Bild-i-bild misslyckades. Orsak: kod 1001: Asset loader error.
Strategi: TWO_PASS. Bak: 1920×1080 rot 90° · 27 s. Front:
1920×1080 rot 270° · 28 s." Alla strategier föll alltså, även
tvåpass utan HUD-overlay och utan stabilisering. Enkelfilms-
exporten fungerar på samma filer, så felet sitter i själva
kompositionen.

Kod 1001 i Media3 1.6.1 är ERROR_CODE_FAILED_RUNTIME_CHECK
(verifierat i ExportException.java), inte ett IO-/behörighetsfel.

## Åtgärder

- **Bort med experimentalSetForceAudioTrack(true).** I Media3
  1.6.1 appliceras den per sekvens (SequenceAssetLoader):
  frontsekvensen har ett spår (video, ljudet borttaget) och får
  då ett påtvingat tyst ljudspår – ett andra ljudspår i
  kompositionen trots att bakfilmen redan har ljud. Misstänkt
  källa till runtime-check-felet i alla strategier.
- **PiP-inmatningarna kopieras till cache-filer** och
  kompositionen läser fil-URI:er i stället för MediaStore
  content-URI:er. Kopiorna raderas när jobbet avslutas eller
  byter strategi; originalen rörs aldrig.
- **Fronten klipps till bakens längd** (27 s mot 28 s i Olegs
  test) via MediaItem.ClippingConfiguration, så
  sekundärsekvensen aldrig är längre än primären.
- **Orsakskedjan i popup/status:** Media3:s meddelande är ofta
  bara "Asset loader error" medan den verkliga orsaken ligger
  i cause-kedjan. Den visas nu ("orsak: IllegalStateException:
  …"), så nästa felbild säger vad som faktiskt hände.

## Verifiering

- 328/328 enhetstester gröna lokalt (2 nya: orsakskedja,
  frontklippning).
- Exportören kompilerad lokalt mot riktiga Media3 1.6.1-klasser
  + android.jar API 35 – rent.
- Actions-bygget och telefontestet återstår: dubbel på, spela
  in 20–30 s, stoppa. Förväntat: en EDITED märkt "✓ PiP" och
  status "lyckades ✓" överst i filmlistan. Faller det igen
  visar popupen nu den underliggande orsaken – skicka
  skärmbild på den.
