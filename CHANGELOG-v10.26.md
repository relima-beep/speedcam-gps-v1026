# SpeedCam GPS v10.26 – trygg bas

## Ändringar från v10.25

- Originalvideon behålls nu som standard efter export. Den tas bara bort om användaren uttryckligen stänger av ”Behåll originalvideo” och exporten lyckats och verifierats.
- Ny inställning för inbränd GPS-HUD. Om både HUD och stabilisering är av hoppar appen över omkodning helt.
- GPS-HUD visar `GPS SÖKER`, `GPS GAMMAL` eller `GPS UTAN HASTIGHET` i stället för att visa 0 km/h eller en gammal hastighet som aktuell.
- CSV lämnar hastighetsfältet tomt när GPS-uppdateringen saknar hastighet, i stället för att skriva 0.
- GPS-uppdateringar stoppas i bakgrunden när ingen inspelning pågår och körs tätare under inspelning än i viloläge.
- Minikartan hämtar inte längre vägar löpande när telefonen står stilla, behåller senaste fungerande karta vid nätverksfel, ignorerar föråldrade kartjobb och har densitetsoberoende zoom.
- HUD-exporten använder binärsökning för GPS-sampel i stället för linjär sökning per bildruta.
- Exportmeddelandet säger ärligt om stabilisering inte kunde appliceras.
- G-mätaren använder lägre sensorfrekvens i förhandsvisningen.
- Projektet är rensat från äldre dubbletter, ändringszippar och test-APK:er.
- Enhetstester för GPS-status och HUD-uppslagning har lagts till.
- Version höjd till `versionCode 34`, `versionName 10.26-trygg-bas`. Application ID är oförändrat.

## Medvetet kvar till nästa etapp

- Segmenterad loopinspelning och foreground service
- Incidentlåsning av videosegment
- Rörlig karta/rutt i exporterad HUD i stället för stillbild
- Synkroniserad front-/bakvideo eller verklig PiP-komposition
- Inkoppling eller borttagning av Effektstudio, utmaningar och livestream
