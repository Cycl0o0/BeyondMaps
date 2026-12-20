# Test data

The answers and the map tiles the tests of the app and of the web version read. All of it is made up: no file here
was recorded from a service, and nothing in it describes a real place. Each file has the shape of what the service it
is named after answers with, so the tests read it with the same code the apps read the real thing with.

## The town

Everything happens in Sainte-Lune, a town that does not exist. Its streets, its shops, its tram, its phone numbers and
the roads that leave it are invented. The coordinates are those of a forest in the west of France, where there is no
town at all.

| | |
|---|---|
| Name | Sainte-Lune, 96100, in the quarter of Vieux-Port |
| Around it | the département of Haute-Rive (96), the region of Pays de Sélène, France |
| Centre | 46.11799, -0.42984: the collegiate church (Collégiale Sainte-Lune) on Place des Éclipses |
| River | la Sélène, along Quai des Syzygies |
| Time | Europe/Paris; the answers are given for Thursday 17 December 2026, around 13:00 |

Streets, from south to north: Quai des Syzygies, Rue des Marées, Rue du Périgée, Rue de l'Apogée, Place des Éclipses,
Rue de la Lune-Rousse, Passage du Halo, Cours des Équinoxes, Rue des Perséides, Cours des Trois-Comètes, Avenue de la
Voie-Lactée, Allée des Noctiluques. From west to east: Rue de la Petite-Ourse, Rue du Gnomon, Rue des Sélénites, Rue
du Cadran-Solaire, Rue de la Grande-Ourse, Boulevard du Zénith.

Places:

| Place | What | Where |
|---|---|---|
| Collégiale Sainte-Lune | church | Place des Éclipses, 46.11799, -0.42984 |
| Le Comptoir des Marées | restaurant | 14 Rue des Marées, 46.11619, -0.43188, 05 36 49 01 42 |
| Parking des Éclipses | car park | Rue des Sélénites |
| Au Croissant de Lune | bakery | 23 Cours des Trois-Comètes, 46.12475, -0.43167 |
| Pharmacie des Trois-Comètes | pharmacy | Cours des Trois-Comètes, 46.12475, -0.42908 |
| Résidence Séléné | hotel | Allée des Noctiluques, 46.12855, -0.43214 |
| Gare de Sainte-Lune | railway station | Boulevard du Zénith, 46.12898, -0.42399 |

Routes inside the town go from Quai des Syzygies (46.11445, -0.43425) to Cours des Trois-Comètes (46.12480,
-0.42472). The drive out of town goes to Clair-de-Terre, some 25 km away; the long one takes the A97 motorway to
Port-Solstice. Neither exists.

Public transport is run by Astrolabe:

| Line | Colour | Text colour | Stops |
|---|---|---|---|
| Tram T1 | `5B3FA0` | none | Port des Syzygies, Marées, Éclipses, Équinoxes, Perséides, Trois-Comètes, Voie Lactée, Noctiluques, Observatoire |
| Bus 12 | `E2A400` | `1A1A1A` | Capitainerie, Gnomon, Port des Syzygies, Grande-Ourse, Zénith, Apogée, Solstice, Aurore, Halle aux Comètes, Planétarium, Gare de Sainte-Lune |
| Bus 5 | none | none | Nadir, Lavoir, Équinoxes, Halo, Solstice |

Coach 301 of Cars de Haute-Rive goes through the town without stopping, from Clair-de-Terre to Port-Solstice.

The tram stops, south to north:

| Stop | Position |
|---|---|
| Port des Syzygies | 46.11457, -0.43067 |
| Marées | 46.11610, -0.43063 |
| Éclipses | 46.11799, -0.43055 |
| Équinoxes | 46.12015, -0.43047 |
| Perséides | 46.12231, -0.43035 |
| Trois-Comètes | 46.12466, -0.43056 |
| Voie Lactée | 46.12662, -0.43060 |
| Noctiluques | 46.12847, -0.43077 |
| Observatoire | 46.13058, -0.43065 |

What can be hired: the town's bikes at their stations (Vélune), scooters and bikes left in the street (Filante, and
Sillage at its parking spots), and shared cars (Carrosse Haute-Rive).

Phone numbers are taken from 05 36 49 00 00 to 05 36 49 99 99, a range the French regulator keeps for fiction: none
can be dialled. Websites are under `example.org`.

Around the church, the tiles and Mapbox's Tilequery tell of the same few things: the church itself, a garden against
its wall (Jardin du Cloître), a stream that runs covered under the street (Ruisseau du Crépuscule), the tram stop, and
the shops of the square (Café de l'Éclipse, Boulangerie du Parvis, La Table de Séléné, Hôtel de l'Astrolabe and
others).

On Cours des Trois-Comètes and on Allée des Noctiluques, the four services know about a hundred and about thirty
businesses, each a part of them. A few are there for what they try: Au Croissant de Lune, known to three services under
three names; L'Heure Bleue, twice in TomTom's tile; a snack bar that Mapbox's map calls « Tacos comète », HERE « Tac'Oz
Comète Vieux-Port » and TomTom « Tac'Oz Comète Sainte-Lune Vieux-Port », across the street from Théâtre du Fanal;
Maison Cassiopée; Le Nadir; and on the other street Résidence Séléné (« Séléné » for HERE, « Sarl Séléné » for TomTom,
« Résidence Séléné Sainte-Lune » for Mapbox), Orbite Location, which rents cars, and Luna Burger. The others are named
by the generator, a trade and a word each: Café de la Carène, Galerie du Zéphyr.

The suggestions of HERE are those of a chain of snack bars, Croq'Lune, with the car park of one of them.

The messages of `alerts.json` come from three networks: Astrolabe in Sainte-Lune (lines T1, 12, 5 and the train R2
to Clair-de-Terre), the trams A, B and C of Port-Solstice, and the buses 1 and 3 of Clair-de-Terre.

## The files

`answers/` holds one answer of a service per file, on one line, as the service sends it.

| Files | Shaped like |
|---|---|
| `mapbox_forward`, `mapbox_reverse` | Mapbox Search Box API: `forward` and `reverse` |
| `mapbox_drive` | Mapbox Directions, `driving-traffic`, with its annotations, lanes and spoken instructions |
| `tilequery` | Mapbox Tilequery over its streets and its terrain |
| `here_discover`, `here_autosuggest`, `here_reverse` | HERE Geocoding and Search |
| `here_drive`, `here_transit` | HERE Routing 8 and HERE Public Transit 8 |
| `tomtom_discover`, `tomtom_reverse` | TomTom Orbis Maps: search and reverse geocoding |
| `tomtom_drive`, `tomtom_walk`, `tomtom_cycle` | TomTom Routing: `calculateRoute`, with guidance |
| `tomtom_incidents` | TomTom Orbis Maps: traffic incidents |
| `esri_find`, `esri_reverse` | ArcGIS geocoding: `findAddressCandidates` and `reverseGeocode` |
| `esri_drive`, `esri_walk` | ArcGIS routing: `solve` |
| `valhalla_bike` | Valhalla: `route` |
| `transit_plan`, `transit_departures`, `transit_vehicles`, `transit_rentals` | MOTIS, the server of Transitous: `plan`, `stoptimes`, `map/trips`, `rentals` |
| `alerts` | the alerts MOTIS gives with a line, each with the town and the lines it was given for |
| `overpass_indoor` | Overpass: the indoor plan of the station, `out geom` |
| `accuweather_*` | AccuWeather: a place by its position, current conditions, twelve hours and five days, in both systems of units |

`tiles/` holds vector tiles (Mapbox Vector Tile 2.1), with the layers and the attributes of each service.

| Files | Shaped like |
|---|---|
| `here.mvt`, `tomtom.mvt` | the tile of zoom 17 under the church: HERE's `omv`, TomTom Orbis |
| `esri.mvt` | the tile of zoom 16 there: Esri's World Basemap |
| `cometes-*.mvt` | the tile of zoom 16 of Cours des Trois-Comètes, by HERE, TomTom, Esri (World Places) and Mapbox (Streets) |
| `noctiluques-*.mvt` | the same for Allée des Noctiluques |

## What the phone app asks through a site

`relay.json` is not an answer. It lists what the phone app asks when it is built to go through a site
([README.md](../README.md#through-a-site)), one request of each kind: the service's door at the site, the method, the
path, and the names of every parameter the app may send with it, whatever is chosen (roads to avoid, a time to leave
or to arrive, places to go by). The tests of the app write it and hold what the app asks against it (`RelayTest`);
those of the web version hold it against what the site passes on, which is nothing else
(`web/test/open/relay.test.ts`, `web/test/worker/relay.test.ts`). `make.mjs` leaves it alone.

## A browser linked to the phone

`pairing.json` lists what the phone app asks of a site when a browser is linked to it, one request of each kind, with
the names of what it sends. The tests of the app write it (`PairingTest`) and those of the site put each request to
the site (`web/test/open/pairing.test.ts`).

`qr.json` holds five texts and the code the site draws for each, row by row, `1` for a dark square. The tests of the
site hold it against what it draws (`web/test/logic/qr.test.ts`), and those of the app turn each into a picture and
read it back (`CodeReaderTest`).

## What is not as a service would have it

A made-up answer is shorter than a real one: it has what the apps read and enough of the rest to look like itself,
not every field. Positions are written with five decimals, where the services give more. A route is true to itself:
its distance is the length of its line, its steps add up to it, and its line is written the way its service writes
lines. Identifiers are drawn from a seed. The elements of the indoor plan have negative numbers, as new ones have in
OpenStreetMap's editors, so that none is taken for a real one. Mapbox and HERE write a phone number without spaces;
here the first writes it as it is dialled in France and the second with spaces. No answer carries the copyright line
its service would add: none of this is a service's data, and the plan says so where Overpass names OpenStreetMap.

## Writing them again

```
node testdata/make.mjs
```

It needs Node 18 or later and nothing else, writes every file of `answers/` and `tiles/` again, and gives the same
bytes each time. To change a file, change `make.mjs`: what a test expects is decided there. A file it does not write
is left alone.
