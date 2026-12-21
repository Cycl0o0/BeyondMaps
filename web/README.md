# BeyondMaps on the web

A site for one household, served by a Cloudflare Worker: the map in a browser, the saved places of the phone, and the
pages that people open when you share your position, a place or a route. You run it yourself, on your own domain and
with your own keys.

| Address | What is there |
| --- | --- |
| `/` | The map, behind the password of the site (`app/`). |
| `/live#…` | The page of a live position, for whoever holds its link (`live.html`, `open/`). |
| the owner's page, `/me#…` in the example | The same page with the owner's name and picture, so that friends know whose link it is. |
| `/join#…` | An invitation to share one's own position through the site. |
| `/place/<id>#…`, `/route/<id>#…` | A place or a route that was sent to someone, opened without the password (`spot.html`). |
| `/api/` | The relay of the live positions, the vault of the saved places, and the way to the map services, whose keys stay on the server (`src/`). |

That is a site of one's own. [A site open to all](#a-site-open-to-all) has the first line, without the password, and
the places and routes that are sent.

What the phone and the site say to each other is written in [`CONTRACT.md`](CONTRACT.md).

The server cannot read the positions nor the saved places: both are sealed on the phone or in the browser, with keys
that never reach it. It never receives the password either. A place or a route that is sent travels in the part of the
link after `#`, which browsers do not send: the server keeps only its number, for thirty days.

The map services are asked by the server, so that no key reaches a browser, except Mapbox's public token (`pk.`), which
draws the map. The site counts what it asks of each service apart from the phone and stops at 30 % of each monthly
allowance. A service without a key is simply off.

The same code also runs [a site open to all](#a-site-open-to-all): the map alone, without a password, for anyone who
comes.

## What it needs

- Node 22.23, 24.22 or 26.12, or later within those lines.
- A Cloudflare account, with the domain of the site among its zones. The site is one Worker; what it keeps (the
  sessions, the shares, the vault, the counters) is in Durable Objects with SQLite storage.
- The key files of the map services, the same ones the phone app is built with: see the root
  [`README.md`](../README.md#keys). `npm run keys` reads them from the folder `keys/` of the project, or from the one
  `keys.dir` names in `local.properties`. A Mapbox public token is the one the site does little without.

The project is set up for Cloudflare's `cf` command line, which `npm install` brings. It has no Wrangler file.

Everything below is run from this folder.

## Whose site it is: `site.json`

Copy the example and fill it in. Git ignores `site.json`; `site.example.json` is used while there is none, which is
enough to build, to test and to try the site on your computer, and not to put it online.

```sh
cp site.example.json site.json
```

| Field | What it is |
| --- | --- |
| `domains` | The host names the site answers at, the first one being its main address: `["maps.example.org"]`. Cloudflare creates the DNS record and the certificate of each. |
| `owner.name` | How the owner is called on their own page and wherever their phone gives no name. |
| `owner.page` | The path of the owner's own page, such as `/me`. `""` for none: their links are then those of `/live`. |
| `owner.picture` | A picture of the owner put in `public/`, such as `/me.png` (png, jpg or webp, square, 256 pixels are plenty). `""` for none: a plain figure stands for them. It is shown on their own page and as their phone on the map; anyone may fetch it. |
| `theme` | The colors of the site: one of the themes listed under [Themes](#themes). |
| `source` | The https address where the code of this site can be had. The app shows it in its settings. |
| `tripadvisorSpent` | Optional. How many of Tripadvisor's thousand answers your key has already given elsewhere; they are given once, not each month. |
| `maps` | Optional. Whose base maps the site draws, among `Mapbox`, `Here`, `TomTom` and `Esri`, the first being the one it opens with: `["Mapbox"]` draws Mapbox's alone. Left out, all four. What a map that is not listed is drawn with (its style, its signs and letters, its tiles, its pictures from above) is not passed on. Its maker is still asked wherever it has a key: the search, the addresses and the ways, and what the app reads in its tiles, which are the places added to Mapbox's map, what is around a point, the heights, HERE's lines of public transport and TomTom's traffic. |
| `share` | Optional. The part of each service's free monthly allowance the site may take, from above 0 to 1. Left out, `0.3`: the rest is left to the phone, which uses the same keys and counts apart. |
| `caps` | Optional. A number of its own for some products, in place of that share: `{"HereSearch": 4000, "Grok": 300}` lets the site ask HERE 4,000 searches and Topo 300 answers a month. `0` shuts a product. The names are those of `shared/products.ts`, and the settings of the app list them with what was taken. |
| `public` | Optional. `true` for [a site open to all](#a-site-open-to-all). |
| `pairings` | Optional, on a site open to all. How many browsers it holds linked to a phone at a time: `500` when left out, `0` to link none. |
| `funding`, `notice` | Optional. Two https addresses the app links to in its settings: where those who use the site can help pay for it, and where it says who runs it. A site open to all also shows the first beside what it has taken of each service. |

The file is read by `scripts/site.mjs` when the site is built, which says what is wrong with it in plain words. Its
values are written into the pages and the Worker at that moment, so a change needs a new build.

BeyondMaps is under the GNU Affero General Public License: whoever uses your site may have the code it runs, changes
included. That is what `source` is for, and `npm run deploy` refuses to go on while it is empty or the example's.

## A site open to all

With `"public": true` the site has no password: anyone who opens it has the map, with your keys, which stay on the
server. It is the map and little else. It has no account and no vault, and relays no position: the pages of a live
position and of an invitation are not there. What a visitor keeps (their saved places, their recent searches, their
settings) stays in their own browser. A place or a route can still be sent as a link, of which the server keeps
nothing at all.

**A browser and a phone.** A visitor who has the app can link the two: the browser shows a code (Yours, Your phone),
the app reads it with the camera (Yours, Link a browser) and shows four digits to type in the browser. Their saved
places are then the same on both, and a place or a route found in the browser is sent to the phone, where it opens the
next time the app is looked at. This is the one thing a public site keeps for someone, and it cannot read it: the two
seal it with a key they agreed on through the code, which never reaches the server. Nobody is named, there is no
account, and a pairing nobody uses for 90 days is deleted. `"pairings": 0` in `site.json` leaves all of it out.
[CONTRACT.md](CONTRACT.md#a-browser-and-a-phone) has the details.

```json
{
	"domains": ["maps.example.org"],
	"public": true,
	"maps": ["Mapbox"],
	"theme": "blue",
	"source": "https://example.org/your-copy-of-beyondmaps",
	"funding": "https://example.org/support",
	"notice": "https://example.org/legal",
	"caps": { "Grok": 300 }
}
```

A public site has no owner's page, so `owner` is left out.

**What it costs you is what you let it take.** Everyone who comes shares what the site may ask of each service in a
month, and it stops there until the next:

- of a service with a free monthly allowance, its `share` of it, or the number `caps` gives that product;
- of the servers that volunteers run, a number that keeps a busy site from wearing them out: 300,000 requests to
  Transitous, 60,000 to Valhalla and 30,000 to Overpass a month, unless `caps` says otherwise;
- of what is paid by the answer, nothing, unless `caps` says how much. That is Topo, whose answers xAI bills by the
  word: a public site has no assistant until `caps` holds a number for `Grok`. What visitors write to it is theirs to
  choose, so that number is what bounds the bill. Tripadvisor gives a thousand answers for the life of a key, then
  bills each: `"TripadvisorContent": 0` keeps a public site away from them.

A `share` of 1, or `caps` above what a service gives free, means your account pays for what goes past. The settings
of the app show everyone what was taken of each service, against what the site may take.

**Each visitor has a part of it.** Nobody signs in, so visitors are told apart by the address they come from (an IPv6
network counts as one). An address may ask 300 questions a minute, and 1,500 tiles and photos; Cloudflare counts that
close to the visitor, before the site does any work (`ASKS` and `BULK` in `cloudflare.config.ts`). The site itself
takes in a day no more than a third of what it may take in a month of each product, so that a bad day, or someone who
comes from many addresses, closes a service until the next day and not until the next month. Of that day an address
may take half (a tenth of what is given once and never again, as Tripadvisor's answers), never more than 5,000 nor
less than 10, and open the map 1,000 times: a household, an office or a phone network is often one address, and the
part is there so that one does not take the day from the others, not to count what a person asks. Yelp and AccuWeather
answer a key 500 times a day and then stop for everyone who shares it, so of them the site's day is its `share` of
that. People behind one address share one part. The site does not keep the addresses: it counts under a number made
from the address and a secret of the day, and deletes both the next day, whether or not anyone comes.

The small allowances are soon reached all the same. Of 5,000 searches a month, a `share` of 0.3 leaves the site 500 a
day and an address 250, and three such days take the month; of 1,000 detailed places, 100 a day for everyone. The apps
then say that the day's allowance is used up, and go on with the services that still answer. A larger `share`, or
`caps`, is how a site gives more.

**Only what the app asks.** The site is not a way to your keys for anything else. It passes on the requests the apps
make, by a list that names each path and each parameter ([`src/rules.ts`](src/rules.ts)); a parameter that is not on
it is refused, since that is where a service is asked for more, or for something billed otherwise. What a parameter
says is wanted in number is what gets counted, and what a request carries in its body is written again with what the
apps put there and nothing else. A page of another site cannot ask at all. To the services the site gives its own
name and nothing of the visitor; [CONTRACT.md](CONTRACT.md#the-services) says what Cloudflare adds.

**The keys.** Give a public site keys of its own where you can, so that one can be changed without touching the
other. `npm run keys` takes them from other folders than the project's, and only those you name:

```sh
npm run keys -- --from ~/keys/public --only mapbox,here,tomtom,arcgis
```

Make its Mapbox token a public one (`pk.`) restricted to the address of the site, in your Mapbox account: the token
is the one key browsers are given, and that restriction keeps another site from drawing maps with it. The pages name
the site to Mapbox for that purpose, and tell no other site anything. It does not stop a program, which can say it
comes from wherever it likes: whoever reads the token off the site can ask Mapbox with it directly, past the site's
counts. That is true of every map drawn in a browser. Give the site a token of its own, which you can replace, and
set an alert on what Mapbox bills.

What a key may be used for in front of the public is written in each service's terms, which are yours to read: a
free plan, or a trial, does not always cover a site open to all.

**The phone app can ask through it.** Built with `relay=https://maps.example.org` in `local.properties`, the app
sends what it asks of the services to the site, which adds the keys: such a build holds none of them but Mapbox's
public token. See [Releases](../README.md#releases) in the root.

To put it online, `npm run password` is not needed. `npm run deploy` says, before it sends anything, which services
anyone will be able to use and up to what number. The first page of a public site may be listed by search engines,
and no other.

## Trying it on your computer

```sh
npm install
npm run password -- --dev     # a password for this computer only
npm run keys -- --dev         # the keys of the services; they are never shown
npm run dev                   # http://localhost:5173
```

To see the page of a live position without a phone, in another terminal:

```sh
npm run members -- add "Trial" --base http://localhost:5173 --out trial.invite
npm run simulate -- --key-file trial.invite --to Home --mode cycle
```

Open the link it prints; Ctrl-C ends the share. The way is a made-up ring, drawn around the point given with
`--at <lat,lon>`. `--still` stays at rest, `--quiet 30` falls silent after thirty seconds, `--from 2400` starts close
to the end.

## Putting it online

```sh
npm install
cp site.example.json site.json   # then say whose site it is
npm run password                 # asks twice, shows nothing
npm run keys
npx cf auth login                # opens the browser, once
npm run deploy
```

`npm run deploy` builds the site, checks that no key is in what browsers are given and that `site.json` is yours, then
sends it. The first time, allow a few minutes for the DNS record and the certificate.

The site names two rate limiters to Cloudflare (`ASKS` and `BULK` in `cloudflare.config.ts`), which only a site open to
all uses. Their `namespace` numbers have to be unlike those of any other Worker of your account: change them if
Cloudflare says they are taken.

`maps.secrets.json` holds the keys and what the password left behind to be recognised by, not the password itself. Git
ignores it. Keep it: every deployment uses it.

If your zone has a firewall in front of the site, look at what it stops. A rule set against attacks can take a
question for one, and answers in the site's place with a page of its own (403): the apps then say a service refuses.
The site already writes for itself what such rules stop most often, the indoor plans asked of Overpass and the stops
of a route asked of Esri, so that neither travels in an address. What people write to Topo is theirs, and a message
that looks like an attack may be stopped all the same. Leaving `/api/maps/` of the site's host out of those rules is
yours to decide: the site checks every request there against its own list before it passes anything on.

To update the site later:

```sh
npm run check && npm test -- run
npm run deploy
```

When a key is added or changed, run `npm run keys` first: it reads the key files again and keeps the rest of
`maps.secrets.json`.

## Linking the phone

In the app, open the sharing screen, type the address of the site (https) and its password, then link the phone. From
then on its saved places are kept in step with the site, and it can show itself on the site's map if you turn that on.

If the app says the server refuses while the password is right, a bot protection of your zone is probably answering in
the site's place: add a rule in Cloudflare that leaves the site's host alone.

## Changing the password

```sh
npm run password
npm run deploy
```

Every browser is signed out and the vault is emptied, since it was sealed with the password of before. On the phone,
unlink it and link it again with the new one: the saved places come back from there. Until then it goes on sharing.

## Inviting someone to share

```sh
npm run members -- add "Zoé" --out zoe.invite
npm run members -- list
npm run members -- revoke <id>
```

Send the link in `zoe.invite` privately, then delete the file: whoever has it shares under that name. The link opens a
page that hands the invitation to the app; it can also be pasted in the app's sharing screen.

## Themes

The colors are those of the phone app. They are not written here: `palette/` in the root computes every theme, by day
and by night, and records them in `palette/palettes.json`, from which `npm run generate` writes
`shared/generated/tokens.css` and `shared/generated/palettes.ts`.

There are four plain themes (`blue`, `teal`, `plum`, `graphite`) and thirteen made from a flag (`rainbow`, `lesbian`,
`gay`, `bisexual`, `transgender`, `genderqueer`, `intersex`, `asexual`, `aromantic`, `agender`, `pansexual`,
`nonbinary`, `genderfluid`).

- The site has one theme, `theme` in `site.json`. The pages anyone may open (the sign-in page, a live position, an
  invitation, a place or a route) always wear it, and so does the icon of the site, which the Worker draws.
- In the app, each person may choose another in Yours, under Display: the plain themes first, then the flags. The choice is kept in that browser
  only and changes nothing for anyone else. Light, dark or as the system is a separate choice.

## HERE's map style

The style of the HERE base map is HERE's own work and is not in this repository. To have that base map on the site,
fetch the style from the root with `./gradlew :app:hereStyle`, then run `npm run generate` here before building. Without
it the HERE base map is listed as unavailable, and everything else HERE gives is unchanged.

## The weather and the assistant

The weather is AccuWeather's, with the key of `accuweather.api`. The server keeps none of its answers and tells the
browser how long its own copy stays good, never more than the two weeks AccuWeather allows. AccuWeather's logo, linked
to its site, goes with each of its figures: the artwork in `app/ui/accuweather/` is AccuWeather's, as it hands it out,
and is not under this project's license ([`licenses/accuweather.txt`](../licenses/accuweather.txt)).

Topo, the assistant, answers with xAI's Grok, with the key of `grok.api`. The browser sends the conversation to the
server, which adds the key and passes the answer on. Topo shows the weather without being given any of its figures:
AccuWeather's terms do not allow them to be handed to a model. Each service has terms of its own, which are yours to
read and keep to.

## Tests

```sh
npm run check        # the types
npm test -- run      # the tests
```

The tests need no key, no password and no network: what the services answer is read from
[`../testdata/`](../testdata/README.md), answers in each service's own format, all of them made up, which the tests of
the phone app read too. `../testdata/relay.json` lists what the phone app asks through a site, and is held here
against what the site passes on; what the web app asks is held against it the same way (`test/logic/asked.test.ts`).
`../testdata/pairing.json` lists what the app asks when a browser is linked, and each request is put to the site;
`../testdata/qr.json` holds codes as the site draws them, which the app's tests read back with its own reader.
They run as two made-up sites which `vitest.config.ts` describes: `maps.example.org`,
a site of one's own, and `open.example.org`, a site open to all.

`test/vectors.json` holds the known answers of the share protocol, of the password, of the vault and of a browser
linked to a phone. The tests of the phone app read the same file, which is how the two are kept to one protocol. `node scripts/vectors.mjs` writes it again,
with Node's own cryptography and not with the code it checks.

## What `npm run generate` does

The phone app and the site have a good deal in common, and none of it is written twice. `npm run generate` takes from
the rest of the project the colors of every theme, the icons, the texts in both languages and HERE's letters (and its
style when it is there). Run it again after a change to any of those; what it writes is committed, apart from HERE's
style.

## Where things are

| Folder | What is in it |
| --- | --- |
| `app/` | The map application: `core/` what it knows, `data/` what it asks of the services, `map/` the map, `model/` and `state/` what it holds, `ui/` what is seen. |
| `open/` | The pages anyone may open: sign-in, a live position, an invitation, a place or a route. |
| `shared/` | What both use: the protocol, the themes, the fonts, and the code a browser shows a phone (`pairing.ts`, `qr.ts`). |
| `src/` | The Worker: the pages, the sessions, the relay, the vault, the map services and their counters, the browsers linked to a phone. |
| `scripts/` | The commands above. |
| `test/` | `logic/` for the application and `worker/` for the server, as a site of one's own; `open-logic/` and `open/` for the same two as a site open to all. |
