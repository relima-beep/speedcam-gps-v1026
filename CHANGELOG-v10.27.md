# SpeedCam GPS v10.27-dashcam

`versionCode 35`, application ID oförändrat (`com.speedcam.gps.stabilizertest`).

## Nytt

### Segmentinspelning med loop och incidentlås
- Ny inställning under **Inställningar → Dashcam: segment, loop och hastighetsvarning**:
  segmentlängd 1/3/5 minuter (standard 3, kan stängas av) och loop-gräns
  2/5/10/20 GB (standard 10).
- När segmenttiden nås avslutas segmentet snyggt (CSV + export som förut, per
  segment) och nästa segment startar automatiskt. Frontkameran segmenteras i
  samma takt; om frontfilen fortfarande avslutas vid segmentbyte startar den
  igen så snart den är klar, så det kan bli en kort lucka i frontvideon.
- Loop: appen registrerar sina egna inspelade filer i ett index. När gränsen
  överskrids raderas äldsta olåsta segment. Filer appen inte själv registrerat,
  låsta filer och det nyss avslutade segmentet raderas aldrig automatiskt.
- Incident (ordentligt ryck, cirka 3,5 g bekräftat eller 4,6 g direkt som i
  v10.26): föregående och aktuellt segment låses 🔒 och raderas aldrig av
  loopen. Filmen stoppar efter 10 sekunder som förut.

### Rörlig karta och rutt i HUD-exporten
- Den inbrända kartan är inte längre en stillbild från inspelningens slut.
  Rutten ritas från GPS-samplena: hela rutten svagt, den körda delen fram till
  bildrutans tid starkt, med aktuell position som röd markör.

### Hastighetsgräns med varning
- Vägens `maxspeed` hämtas från OpenStreetMap/Overpass med cache och
  återhållsam hämtning (vid förflyttning, aldrig oftare än var 20:e sekund).
- Gränsen visas som rund skylt uppe till vänster i live-HUD. `--` betyder att
  gränsen är okänd eller för gammal – en gammal gräns visas aldrig som aktuell.
- Vid mer än 5 km/h över gränsen blir hastigheten röd och en diskret
  ljudsignal hörs, högst var 15:e sekund. Kan stängas av i dashcam-inställningarna.
- OBS: gränsen kommer från OpenStreetMap och kan saknas eller vara fel på
  vissa vägar. Skyltarna längs vägen gäller alltid.

## Testa

- [ ] Sätt segmentlängd 1 minut, spela in drygt 2 minuter: två segment sparas
      och inspelningen fortsätter av sig själv (status visar SEGMENT 2).
- [ ] Dubbelkamera på: frontsegment sparas i samma takt.
- [ ] Skaka fram ett incidentstopp (rejält ryck): toast om låst segment,
      nedräkning 10 s, segmenten finns kvar efteråt.
- [ ] Exportera med HUD på och kör en sväng: rutten växer fram i den
      inbrända HUD-rutan och markören följer körningen.
- [ ] Kör på väg med känd gräns: skylten visar gränsen; kör (säkert) över
      gräns + 5: röd hastighet och ett pip, inte konstant pipande.
- [ ] Flygplansläge/inomhus: skylten visar `--`, ingen varning.
