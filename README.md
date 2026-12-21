# BeyondMaps

A map app for Android, iPhone and iPad that puts the same question to several map services and shows what each of
them answers. A place, an address or a route is asked of Mapbox, HERE, TomTom and Esri at once, and of the open
services Transitous and Valhalla. The app keeps the best of each answer and says which service it comes from.

There is a phone app, a companion for Wear OS, a screen for Android Auto, an [app for iPhone and iPad](#iphone-and-ipad)
and a [web version](web/README.md), open to all at [beyond.maps.cyclooo.fr](https://beyond.maps.cyclooo.fr). You can
take a [release](#releases), or build the app with your own keys: a service you have no key for is switched off. The
app speaks English and French.

## What it does

- **Search.** Places, addresses, categories, coordinates and Plus Codes, asked of the four services. A place's page
  gathers its opening hours, photos, busy hours, and its reviews on Yelp and Tripadvisor.
- **Routes** by car, public transport, bike and on foot, from every service that knows the mode. The same way is listed
  once, with the services that propose it and the time each of them gives. Traffic, incidents, tolls, climbs, and what
  each way emits in CO₂ (ADEME's figures).
- **Guidance.** Voice, lanes, speed limits, a live notification and a small window over other apps. It goes on in the
  car (Android Auto) and on the wrist (Wear OS), where each instruction taps a rhythm that says which way to turn.
- **Public transport**, from Transitous: departures, the service alerts that concern your trip, trams and buses moving
  on the map, and the shared bikes, scooters and cars nearby.
- **A point of the map.** Its address according to each service, what is around it, its altitude, its coordinates in
  several systems, the sun there.
- **Weather**, from AccuWeather, on the map and for the time you arrive at the end of a route.
- **Indoor plans** of the buildings mapped in OpenStreetMap, floor by floor.
- **The map without a network**, along a route or for an area you choose to keep.
- **Location history**, kept on the phone only: places, trips, the tram or bus line you took, a calendar, imports from
  Google Maps Timeline and GPX, GPX export, and the story of your year (Maps’Wrapped), which the app tells from
  6 November to 6 January.
- **Live sharing** of your position through a site of your own, sealed on the phone: the server passes on what it
  cannot read. A place or a route can be sent as a link in the same way.
- **A browser linked to the phone.** A BeyondMaps site shows a code, the phone reads it: the saved places are then the
  same on both, and a place or a route found on the large screen is sent to the phone. Sealed between the two.
- **How far?** What can be reached in 15 to 60 minutes. **Measure.** Distances, areas, climbs.
- **Four base maps.** Mapbox Standard, HERE Berlin, TomTom Street and ArcGIS Navigation, by day, by night and from
  above.
- **Topo**, an assistant. A question in plain words is answered with the app's own tools, by xAI's Grok.
- **Widgets** for your position and for the next departures of the nearest stop.
- **Themes.** Four plain ones and thirteen pride flags, described [below](#themes).

## Building

You need JDK 17 or later and the Android SDK with platform 37; Android Studio brings both. The phone app asks for
Android 14, the watch app for Wear OS 3.

```sh
./gradlew :app:assembleDebug      # "BeyondMaps Lab", which installs next to the final build and has its own data
./gradlew :app:assembleRelease    # the final build
adb install -r app/build/outputs/apk/release/app-release.apk
```

`-Plab` gives the final build the Lab's name, to try it before it replaces the one you use.

What belongs to your computer goes in `local.properties`, which git ignores:

| Property | What it is for |
| --- | --- |
| `sdk.dir` | The Android SDK. Android Studio writes it. |
| `keys.dir` | The folder of the key files, when it is not `keys/`. |
| `release.store`, `release.storePassword`, `release.alias`, `release.keyPassword` | The key the final build is signed with. Without one it is signed with your computer's debug key, which is enough for a phone you install on over USB. |
| `abi` | The processors to build for, when the phone is not 64-bit ARM: `abi=arm64-v8a,x86_64`. |
| `tripadvisor.spent` | How many of Tripadvisor's thousand answers your key has already given elsewhere. |
| `maps` | The base maps the build offers, among `Mapbox`, `Here`, `TomTom` and `Esri`: `maps=Mapbox,Here`. Left out, all four; with one alone, the app shows no choice of map. It is the map that is left out, not its maker: wherever there is a key, the app still searches there, asks it the way, and reads in its tiles the places it adds to the map, what is around a point and, for HERE, the lines of public transport. |
| `relay` | The address of a site that asks the services in the app's place, and keeps their keys: `relay=https://maps.example.org`. See [Through a site](#through-a-site). |

Two addresses go in `gradle.properties`, or on the command line as `-Psource.url=…`: `source.url`, where the code of the
build can be read, and `funding.url`, where those who use the build can help pay for the keys it runs on. The settings
of the app link to each one that is set.

### Keys

One key per file, on its first line, in a folder named `keys/` at the root. The folder and every `*.api` file are
ignored by git. A key is read when the app is built and ends up inside the APK, so do not hand out an APK built with
your keys.

| File | Service | What it gives |
| --- | --- | --- |
| `mapbox.api` | [Mapbox](https://account.mapbox.com), a public token | The map itself, which its SDK draws whatever the base map, and search, addresses, routes, reach. The app does little without it. |
| `here.api` | [HERE](https://platform.here.com) | Search, addresses, routes, public transport, tolls, a base map. |
| `tomtom.api` | [TomTom](https://developer.tomtom.com) | Search, addresses, routes, incidents, traffic, a base map. |
| `arcgis.api` | [Esri ArcGIS](https://location.arcgis.com) | Search, addresses, routes, elevation, a base map. |
| `yelp.api` | [Yelp](https://docs.developer.yelp.com) | Reviews. |
| `tripadvisor.api` | Tripadvisor, a key of its Terra platform | Reviews. |
| `accuweather.api` | [AccuWeather](https://developer.accuweather.com) | The weather. |
| `grok.api` | [xAI](https://console.x.ai) | Topo, the assistant. Paid by the token. |

Transitous (public transport), Valhalla (routes) and Overpass (indoor plans) need no key. They are run by volunteers:
the app asks them sparingly, and so should whatever you build on it.

Most of these services give a free allowance each month. The app counts what it asks of each, shows it in
**Yours › Map services**, and with **Stay free of charge** stops asking a service at 95 % of its allowance; the others
then answer alone. Each service has terms of its own, which are yours to read and keep to. AccuWeather's are the
strictest, and what the app does about them is in [`licenses/accuweather.txt`](licenses/accuweather.txt).

### Keys typed in the app

A key can also be given on the phone, in **Yours › Map services › Keys**: one field for each service of the table above.
A key typed there takes the place of the build's, and a build made without any key works once it has its own. They are
kept on that phone alone, sealed with a key of the Android Keystore, and go to no backup nor to another phone. The app
starts again when they are saved. For Mapbox it has to be a public token (`pk.`): the app refuses any other.

Mapbox's token comes first. Its SDK draws the map whatever the base map, and makes none without a token: until one is
typed the app shows no map and says so, and the map of HERE, TomTom or Esri waits for it too. The search, the routes
and the rest of a service work with that service's key alone.

### Through a site

With `relay` in `local.properties`, the build is given no key but Mapbox's public token, whatever is in `keys/`. It asks
the services that want a key at `<relay>/api/maps/<service>/…`, which is the [web version](#the-web-version) run as a
[site open to all](web/README.md#a-site-open-to-all): the site keeps the keys, counts what is taken and stops at the
numbers it was given. The phone still draws Mapbox's map itself, with the build's token, and that is the only base map
of such a build. Nothing else is missing from it: the search, the addresses and the ways of HERE, TomTom and Esri, the
places they add to the map, what is around a point, the lines of public transport and the traffic all come through
the site. Transitous, Valhalla and Overpass are asked as before. **Yours › Map services** shows what the site has
taken of each service, and there is no key to type.

What the app asks through a site is written down in [`testdata/relay.json`](testdata/relay.json), one request of each
kind with every parameter it may carry. The tests of the app hold what it asks against that file, and those of the web
version hold the file against the site's rules, which pass on nothing else. After changing what a service is asked,
write it again:

```sh
./gradlew :app:testDebugUnitTest --tests '*RelayTest*' -Drelay.write=true
```

`relay=http://localhost:8787` is taken as well, by `assembleDebug` alone, to try a site that runs on your computer
(`http://10.0.2.2:8787` from an emulator).

### HERE's map style

The style of the HERE base map is HERE's own work and is not in this repository. With `here.api` in place, fetch it
once:

```sh
./gradlew :app:hereStyle
```

It is written to `app/src/main/assets/here/`, which git ignores. A build made without it asks HERE for the style the
first time its map is drawn, with the key it has, and keeps it on the phone.

### The watch

```sh
./gradlew :wear:assembleRelease
adb -s <watch> install -r wear/build/outputs/apk/release/wear-release.apk
```

The watch app has the same application id as the phone's and must be signed with the same key: Wear OS only lets two
apps talk when both match. Its map is Mapbox's and needs Mapbox's token: the one of `mapbox.api` or, when it was built
without it, the one of the phone's app, which hands it over: until then the watch shows no map and says to open the
phone's app. A build whose `maps` leaves Mapbox out has no map on the wrist. Its screens are drawn on your computer, without a watch,
by `./gradlew :wear:updateDebugScreenshotTest`; the pictures are in `wear/src/screenshotTestDebug/reference/`.

### Android Auto

Android Auto opens a navigation app only when Android has it down as installed from Google Play. `install-car.sh`
installs the final build through the phone's own installer, which writes that down; `adb install` works too, but takes
it away, and the app then leaves the car until the next `./install-car.sh`. Google may close this door one day. The app
on the phone does not depend on it.

To try it without a car, use Google's [Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu).

### Default map app

In the app: **Yours › Default map app**. For web links to maps, adb does it in one go:

```sh
adb shell pm set-app-links-allowed --user 0 --package com.google.android.apps.maps false
adb shell pm set-app-links-user-selection --user 0 --package org.beyondmaps true all
```

To go back, run the first with `true` and the second with `false`.

### iPhone and iPad

[`ios/`](ios) is the app for iPhone and iPad, written in Swift: the same screens and the same services as on Android,
built with the same keys, read from the same places (`keys/`, `local.properties` and `gradle.properties`). It asks for
iOS 17. Building it takes a Mac with Xcode 26 and [XcodeGen](https://github.com/yonaskolb/XcodeGen), which makes the
Xcode project from `ios/project.yml`:

```sh
cd ios
xcodegen generate
open BeyondMaps.xcodeproj
```

Choose your team under **Signing & Capabilities**, then run it on your phone. Mapbox's SDK comes through Swift Package
Manager at the first build.

Each release also has the app built, in the same two ways as on Android (`BeyondMaps-iOS-<version>-open.ipa` and
`-ready.ipa`), but not signed: Apple installs an app only once it is signed, and signs one for everyone only through its
store. Sign it with your own Apple account as you install it, with AltStore, SideStore or Sideloadly for instance. With a
free account, that signature lasts seven days, as it does for an app run from Xcode.

What it does not have: the watch, the car, the widgets, and the notifications of guidance, of the history and of
sharing. Mapbox gives the plans of buildings to its Android SDK alone, so the floors indoors come from OpenStreetMap.
iOS gives the position to an app closed by the system, but not to one the person has swiped away: the history and
sharing stop then, until the app is opened again. An invitation to follow someone is pasted in the app, or typed in
its search.

The colors of the themes, the icons and the texts are written once, in the Android app; `swift scripts/generate.swift`,
in `ios/`, makes the iOS app's copies of them. The few texts that say something else on an iPhone are in
[`ios/texts/`](ios/texts), laid over Android's.

## Releases

Pushing a tag `v<version>` builds the phone app, the watch app and the app for iPhone and iPad, and attaches them to a
release of that name ([`.github/workflows/release.yml`](.github/workflows/release.yml)). The version is `versionName` in
`app/build.gradle.kts` and `MARKETING_VERSION` in `ios/project.yml`, which the tag has to match. Each app comes in two
builds:

| Build | What it holds | What it does |
| --- | --- | --- |
| `open` | No key. | Every base map, once you have typed a Mapbox token: its SDK draws them all. Each service works once you have typed your own key for it, in **Yours › Map services › Keys**; the keys stay on the phone. |
| `ready` | Mapbox's public token. | Works as it is, on Mapbox's map alone. What it asks of the other services goes through a [site open to all](web/README.md#a-site-open-to-all), which holds their keys. |

On Android, both are the same app under the same name, signed with the same key: one can be installed over the other.
The iOS app is not signed ([iPhone and iPad](#iphone-and-ipad)).

**A key inside an app is not a secret.** Whoever has the file can read the key out of it and use it without the app,
its counters or its limits. Mapbox's public token is made to be handed out that way, though what is asked with it is
still counted on your account. The other keys are not, and with Topo's or Tripadvisor's it is your money that is
spent. So the `ready` build holds none of them: the site it asks through keeps them, counts what each visitor takes
and stops at the numbers you gave it.

The workflow takes what it needs from the repository's settings (**Secrets and variables › Actions**):

| Name | Kind | What it is |
| --- | --- | --- |
| `RELEASE_KEYSTORE` | secret | The key that signs every release, as base64: `base64 -i release.jks`. A phone only updates an app signed with the key of before, so keep that file for good, and somewhere else too. |
| `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` | secrets | The password of that file, the name of the key in it, and the key's own password, which may be left out when it is the file's. |
| `MAPBOX_TOKEN` | secret | A Mapbox public token (`pk.`) for the `ready` build. Without it, `open` alone is built. Give the build a token of its own, which can be replaced without touching anything else. |
| `RELAY_URL` | variable | The address of the site the `ready` build asks through: `https://maps.example.org`. Without it that build has Mapbox's services and those that need no key. |
| `FUNDING_URL` | variable | Optional. Where those who use the `ready` build can help pay for what it asks: the app links to it in its settings. |

Without `RELAY_URL`, it also takes `HERE_KEY`, `TOMTOM_KEY`, `ESRI_KEY`, `YELP_KEY`, `TRIPADVISOR_KEY`,
`ACCUWEATHER_KEY` and `GROK_KEY` as secrets, and writes those it is given into the `ready` build. That suits a
repository only you can see: read the paragraph above before you publish such a build. With `RELAY_URL` they are not
read at all, and a build that names a site never holds another key than Mapbox's.

Run by hand (**Actions › Release › Run workflow**), it builds the same files and publishes nothing: they stay with the
run for a week. On your computer, `maps=Mapbox` and `relay=<address>` in `local.properties` make the `ready` build.

## Themes

The phone, the watch and the web version wear the theme chosen in the settings, under **Display**. The plain ones are
Blue, which is the default, Teal, Plum and Graphite. The flags are the rainbow, lesbian, gay, bisexual, transgender,
genderqueer, intersex, asexual, aromantic, agender, pansexual, non-binary and genderfluid flags.

A theme is given as two colors, and for a flag its stripes. Everything else is worked out from them in
[`palette/`](palette/src/main/kotlin/org/beyondmaps/palette): text and grounds, by day and by night, and the land,
water and roads of the map. To add one:

1. Describe it in `Palettes.kt` and add it to `all`.
2. Name it: `palette_<id>` in the two `strings.xml` of the app, and in `paletteName` of `ui/SettingsUi.kt`.
3. Run `./gradlew :palette:record :palette:test`. `record` writes `palette/palettes.json`, from which the web version
   takes its colors, and the tests hold every theme to the same rules: text can be read on its ground, a stripe is seen
   at night.
4. Look at it. `./gradlew :app:updateDebugScreenshotTest` draws every theme, by day and by night, on the parts the
   screens are made of; the pictures are in `app/src/screenshotTestDebug/reference/`.

## The web version

[`web/`](web/README.md) is a site served by a Cloudflare Worker, which you run yourself, on your own domain and with
your own keys. It is one of two things:

- **A site of one's own**, for one household: the map in a browser behind a password, the saved places of the phone,
  and the pages that people open when you share your position, a place or a route. The phone is linked to it from its
  sharing screen, by the site's address and its password.
- **A site open to all**: the map alone, without a password, for anyone who comes, each visitor being held to a part of
  what the site may ask of your keys. The `ready` builds of the [releases](#releases) ask their services through such
  a site, and a browser open on it can be linked to the app by a code it shows.

What the phone and the site have agreed on is written in [`web/CONTRACT.md`](web/CONTRACT.md).

## Privacy

There is no account, no analytics, and Mapbox's telemetry is switched off. Searches, saved places and the location
history stay on the phone and out of cloud backups. A site of your own, once the phone is linked to it, keeps your
saved places and passes on your live position, both sealed on the phone with a key it never sees. Your password is not
sent to it either, only a proof that you know it.

Each service receives the question it is asked, with the area of the map or your position when the answer needs them;
a route is asked of every service that knows the mode. AccuWeather is given the middle of a square of about 5 km, not
the point. Topo's conversations go to xAI, and your history only when you allow it.

A `ready` build asks the services through the site it was built for, as a browser does on a site open to all. That
site sees the address a question comes from and the question itself, passes it on in its own name, and keeps neither.
It counts what each address takes in a day, under a number made from the address and a secret of the day, and throws
both away the next day.

A browser linked to the phone has your saved places too, and what it sends the phone passes through the site it is
open on. Both are sealed with a key that the phone and the browser agree on through the code, which the site never
has. The app asks for the camera to read that code, and for nothing else: it looks at each picture for a code and
keeps none. The code can be pasted instead.

## Tests

```sh
./gradlew :palette:test :link:test :app:testDebugUnitTest :wear:testDebugUnitTest
./gradlew :app:validateDebugScreenshotTest :wear:validateDebugScreenshotTest
(cd ios && swift test)
```

The second line draws the themes, AccuWeather's logo where the app shows it, a row of actions with a long label and the
watch's screens again, and compares them with the pictures kept in the repository. The third tests the engine of the iOS
app, on a Mac.

GitHub runs the first line and the web version's tests at each push to `main` and on each pull request
([`.github/workflows/check.yml`](.github/workflows/check.yml)). On a Mac, it also checks that the iOS app's texts,
colors and icons are still the Android app's, runs the third line, and builds the iOS app for the simulator, without a
key.

The services are not called by the tests. What they answer is read from [`testdata/`](testdata/README.md): answers in
each service's own format, all of them made up, in a town that does not exist. The web version has tests of its own
(`npm test` in `web/`), which read the same folder.

## The code

| Folder | What is there |
| --- | --- |
| `app/` | The phone app. `core/` is plain Kotlin and tested: geodesy, how the services' answers are weighed against each other, guidance, the reading of history files, vector tiles. `data/` holds the services, their allowances and what is stored; `map/` the rendering; `ui/` the screens, in Compose; `car/` the screen of the car; `location/` where the phone is; `guidance/`, `history/` and `live/` what runs while the app is closed; `widget/` the widgets; `watch/` what is sent to the watch. |
| `wear/` | The watch app and its tile. |
| `ios/` | The app for iPhone and iPad. `BeyondMaps/Engine/` is plain Swift and tested, like `core/` and `data/` on Android; `UI/` holds the screens, in SwiftUI, `Map/` the rendering, `Location/` where the phone is, `Guidance/`, `History/` and `Live/` what runs while the app is in the background. |
| `link/` | What the phone and the watch say to each other. |
| `palette/` | The themes. |
| `web/` | The web version. |
| `testdata/` | What the tests are given in place of the services. |
| `licenses/` | The notices of what comes with the app. |

## Support

Past what each map service gives for free, every request is billed to whoever holds the keys. To help pay for the ones
behind [this project's public site](https://beyond.maps.cyclooo.fr) and its `ready` builds:
[ko-fi.com/cycl0o0](https://ko-fi.com/cycl0o0).

## License

Copyright © 2026 the BeyondMaps contributors.

BeyondMaps is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version. It is distributed in the hope that it will be useful, but without any warranty; without even the implied
warranty of merchantability or fitness for a particular purpose. See [`LICENSE`](LICENSE) for the details.

If you run a changed version of the web part for other people, the license asks you to offer them its source. Set
`source.url` in `gradle.properties` to your repository, and the settings of the app will link to it.

What comes with the app keeps its own license, in [`licenses/`](licenses): the icons are Phosphor's (MIT), the type is
Bricolage Grotesque, with Barlow on the web's open maps and FiraGO on HERE's (SIL Open Font License). The app is built
with the Mapbox Maps SDK and Google Play services, which are not free software and have terms of their own. So do the
map services: their names, logos and data are theirs. AccuWeather's logo is in this repository because its terms ask
for it beside its data; it stays AccuWeather's, and the license above does not cover it
([`licenses/accuweather.txt`](licenses/accuweather.txt)).
