# What the phone and the site agree on

One Worker serves a site: the map in a browser, for whoever has the password; the page of a live position, for whoever
holds its link; and what the phone needs of it, which is written here. The phone is given the address of the site by the
person who links it, and speaks to no other.

Everything is JSON, base64url without padding (RFC 4648 §5), times in epoch milliseconds, errors as
`{"error":"<code>"}`, `Cache-Control: no-store`. Only https is answered (403 `https_required`), apart from a server on
the same computer. A body is 8 kB at most, apart from an item of the vault.

Known answers for all of the cryptography below are in [`test/vectors.json`](test/vectors.json), which the tests of the
site and those of the phone both read.

## The password

Chosen by the owner on their computer (`npm run password`). Neither the server nor the phone ever keeps it, and it is
never sent.

- `GET /api/v1/account` (public) → `{"salt","iterations"}`; 503 `not_set_up` before a password is chosen. Salt: 16
  random bytes. Iterations: 600000.
- `root` = PBKDF2-HMAC-SHA256(password in NFKC then UTF-8, salt, iterations), 32 bytes.
- `proof` = HKDF-SHA256(root, salt of 32 zero bytes, info `beyondmaps/v1/proof`), 32 bytes. Sent as base64url: it opens
  a session.
- `vaultKey` = HKDF-SHA256(root, the same zero salt, info `beyondmaps/v1/vault`), 32 bytes. Never leaves the browser or
  the phone.
- The server keeps base64url(SHA-256(proof as base64url text)), as a secret.

| Request | Who | Answers |
| --- | --- | --- |
| `POST /api/v1/session` `{proof}` | anyone | 200 and a cookie (`__Host-`, HttpOnly, Secure, SameSite=Lax, 30 days) · 401 `wrong_password` · 429 `too_many_attempts` with `Retry-After` |
| `DELETE /api/v1/session` | session | 204 |
| `POST /api/v1/devices` `{proof, name}` | anyone | 201 `{id, name, key, createdAt}` · 400 `invalid_name` · 401 · 429, as above |
| `GET /api/v1/devices` | session or device | 200 `{devices: [{id, name, createdAt, lastUsedAt}]}` |
| `DELETE /api/v1/devices/{id}` | session, or that device | 204: its live shares end with it |
| `GET /api/v1/map` | session | 200 `{token, services}`: Mapbox's public token (`pk.`), with which the browser draws the map, and which of `mapbox`, `here`, `tomtom`, `esri`, `yelp`, `tripadvisor`, `accuweather` and `grok` have a key on the server. No other key ever reaches a browser |
| `GET /api/v1/services` | session | 200 `{services}`: that list alone, for what draws its map by itself |

A device is a phone that was linked with the password. Its key is 32 random bytes as base64url (43 characters), sent as
`Authorization: Bearer <key>`. It is accepted wherever the relay takes a member key.

## The relay

A live share is addressed by a secret that only ever travels in the part of its link after `#`. The relay knows the
share by an id derived from that secret, and keeps positions it cannot read.

- `secret`: 32 random bytes.
- `id` = base64url(HKDF-SHA256(secret, salt of 32 zero bytes, info `beyondmaps/v1/id`), 16 bytes): 22 characters.
- `key` = HKDF-SHA256(secret, the same zero salt, info `beyondmaps/v1/key`), 32 bytes.
- A position is the JSON below, sealed with AES-256-GCM under `key`: random 12-byte IV, the 16-byte tag appended,
  additional data `beyondmaps/v1/<id>`. It is sent as `{seq, iv, ct}`.
- A write token is 32 random bytes as base64url. Whoever starts a share chooses one and gives the relay
  base64url(SHA-256(token as text)); the token then signs every position and the end of the share. Member keys and
  device keys are kept the same way.
- The link is `<server><path>#<secret as base64url>`, `path` being what `GET /api/v1/me` answers.

| Request | Who | Answers |
| --- | --- | --- |
| `GET /api/v1/me` | member or device | 200 `{name, maxShareMs, maxActiveShares, live, own?}` · 401 `unauthorized` |
| `PUT /api/v1/shares/{id}` `{writeTokenHash, expiresAt}` | member or device | 201 `{id, createdAt, expiresAt}`, 200 when it is asked again · 400 `invalid_share` · 401 · 409 `share_exists` · 429 `too_many_shares` |
| `POST /api/v1/shares/{id}/updates` `{seq, iv, ct}` | write token | 200 `{viewers, expiresAt}` · 400 `invalid_update` · 401 · 404 `not_found` |
| `DELETE /api/v1/shares/{id}` | write token | 204 · 401 · 404 |
| `GET /api/v1/shares/{id}` | anyone | 200 `{id, createdAt, expiresAt, serverTime, viewers, update}` · 404 |
| `GET /api/v1/shares/{id}/ws` | anyone | a WebSocket · 404 · 426 `upgrade_required` · 429 `too_many_viewers` |
| `GET /api/v1/shares/{id}/map` | anyone | 200 `{token}` · 404 · 503 `no_key` · 429 `over_allowance` |

`GET /api/v1/me` says who the key belongs to and what it may do: a share lasts `maxShareMs` at most (seven days), and
`maxActiveShares` (five) may run at once. `live` is the path of the page that shows a live position, `/live`. A device
of the owner is told `own` too, when the site has such a page (`owner.page` in `site.json`): the same page with the
owner's name and picture, for their friends to know them by. The phone makes its links with one or the other, as the
owner chooses, and with `live` when there is no `own`.

`expiresAt` is when the share ends, or `null` for a share without an end, which the relay ends after thirty days
without a position. `update` is the last position, `{seq, iv, ct, receivedAt}`, or `null` before the first. `ct` is 17
to 4096 bytes. A share that has ended leaves nothing behind: its id answers 404.

The WebSocket only speaks to its viewers, fifty at most. It says `{"type":"hello","expiresAt","serverTime","update"}`
first, then `{"type":"update","update":{…}}` for each position and `{"type":"ended","reason"}` at the end, `reason`
being `stopped` or `expired`. The text `ping` is answered `pong`; anything else a viewer sends closes it.

`GET /api/v1/shares/{id}/map` gives Mapbox's public token, with which the page of a live position draws its map, while
the share runs and the site has not gone past its share of the maps of the month. Without it the page draws
OpenStreetMap's.

### A position

`{"v":1,"seq","t","lat","lon", …}`: `seq` counts up with every position of a share, `t` is when it was measured. The
rest is optional, and a reader drops what is not of the right type:

| Field | What it is |
| --- | --- |
| `sent` | When the phone sent it. |
| `acc`, `alt` | The accuracy radius and the altitude, in meters. |
| `spd`, `crs` | The speed in meters per second, the direction of travel in degrees from north. |
| `src` | What the position is based on: `satellite`, `wifi`, `cell`, `network`, `fused`. |
| `addr`, `town`, `country` | The address on one line, and its town and country. |
| `name` | Who is sharing, when they typed a name in the app. Without one, the owner's own page says the owner's name and the page of anyone's share says none. |
| `bat`, `chg` | The battery, 0 to 100, and whether it is charging. |
| `dest`, `eta`, `mode` | Where they are going, when they arrive there, and how: `drive`, `transit`, `walk` or `cycle`. |
| `still` | Since when they have not moved. |

A phone with nobody watching sends every 15 s on the way and at least every 110 s at rest; with someone watching, every
2 to 5 s on the way and every 30 s at rest. A page treats a position as live for 120 s.

### Other people

The owner may let other people share through the site (`npm run members`). A member has a key like a device's, and may
do with it what the table above says of a member; the vault is not theirs. An invitation is base64url of the JSON
`{"v":1,"server","key","name"}`, `server` being the origin of the site and `name` 1 to 40 characters. It travels as
`<server>/join#<invitation>`, a page that hands it to the app as `beyondmaps://join?c=<invitation>`.

## The vault

What the phone and the web share, sealed with `vaultKey`: the server cannot read it. AES-256-GCM, random 12-byte IV, tag
appended, additional data `beyondmaps/v1/vault/<name>`.

| Request | Who | Answers |
| --- | --- | --- |
| `GET /api/v1/vault` | session or device | 200 `{items: {<name>: {rev, updatedAt}}}` |
| `GET /api/v1/vault/{name}` | session or device | 200 `{rev, iv, ct, updatedAt}` · 404 |
| `PUT /api/v1/vault/{name}` `{baseRev, iv, ct}` | session or device | 200 `{rev}` · 409 `newer` `{rev}` · 413 |

When the password changes, so does `vaultKey`: the vault is emptied, since no one could read it any more, and a phone
linked with the password of before is refused there (401 `linked_before`) until it is linked again. Its shares go on.

`baseRev` is the revision the change was made from, 0 for a new item. Items, 256 kB at most each:

- `places`: `{"v":1,"places":[…]}`, each as `SavedPlace` is written by the phone (`data/Store.kt`), plus `updatedAt`
  and, for one that was removed, `"deleted":true` (kept 90 days). Two versions are merged place by place, the latest
  change winning.
- `phone`: `{"v":1,"secret","name"}`: the share without an end by which the web shows its owner's phone, when they
  turned that on. `name` is `null` when no name was typed in the app; the web then says the owner's.

## Places and ways

A place or a way sent to a friend, who opens it without the password: `/place/<id>#<spot>` or `/route/<id>#<spot>`.
What it shows is in the part after `#`, which no browser sends: the server keeps only the id, and when it stops drawing
the link's map.

| Request | Who | Answers |
| --- | --- | --- |
| `POST /api/v1/spots` | session or device | 201 `{id, expiresAt, by}` |
| `GET /api/v1/spots/{id}/map` | anyone | 200 `{token}` · 404 · 503 `no_key` · 429 `over_allowance` |

`id` is 22 base64url characters; `expiresAt`, 30 days later, in epoch milliseconds; `by` is the owner's name
(`owner.name` in `site.json`), which the page says sent it. The map is Mapbox's while the id is young and counts as
`/api/v1/shares/{id}/map` does; then, or without it, OpenStreetMap's. The page itself goes on showing what its link
carries.

`<spot>` is JSON, compressed with raw deflate (RFC 1951, no header), in base64url without padding; at most 16 kB of
link and 64 kB of JSON. The phone (`core/SpotLink.kt`) and the web (`shared/spot.ts`) write the same:

- a place: `{"v":1,"k":"place","n","c"?,"a"?,"p":[lat,lon],"t"?,"w"?,"b"?}`: its name, what it is (`Café`), its address
  on one line, its phone and its website, and who sends it;
- a way: `{"v":1,"k":"route","m","f":{"n","p"},"to":{"n","p"},"d","l","g","s"?,"dep"?,"arr"?,"legs"?,"q"?,"b"?}`: `m`
  is `drive`, `transit`, `walk` or `cycle`; `d` seconds and `l` meters; `g` the way as an encoded polyline of precision
  5, kept to 400 points; `s` its main roads; `dep` and `arr` in epoch milliseconds, when it is for a time; `q` true for
  the quiet way by bike. Each of `legs` is a ride or a walk of public transport:
  `{"m","l"?,"c"?,"tc"?,"h"?,"f","t","dep","arr"}`, `m` being MOTIS's mode (`WALK`, `BUS`, `TRAM`…), `l` the line, `c`
  and `tc` its colors as `#rrggbb`, `h` where it goes, `f` and `t` where it is taken and left.

Anyone can write such a link, so the page checks what it reads field by field and only ever shows it as text:
characters that move or hide text are taken out and lengths cut, a website must be `http` or `https`, a phone only
digits, spaces and `+().-`, a color `#rrggbb`, a point within the earth, a polyline only `?` to `~`. What is not right
is left out; without a name and a point, or a way, the page says the link is broken.

## The services

The keys of the map services stay on the server. Whoever may use the map asks the services through it, with the
request each service documents, less its key:

`GET` or `POST` `/api/maps/<door>/<path>?<query>`

| Door | What is asked through it |
| --- | --- |
| `mapbox` | Search, addresses, a place's details, routes, reach, what is around a point, and the tiles its places are read from. Its map itself is drawn by the browser, with the public token. |
| `here` | Suggestions, search, addresses, routes, public transport, tolls. The tiles in which the app reads what HERE knows: the places, what is around a point, the heights, the lines of public transport. What its map is drawn with. |
| `tomtom` | Search, addresses, routes, incidents, traffic. The tiles in which the app reads the places, what is around a point and the heights. What its map is drawn with. |
| `esri` | Addresses, routes, elevation. The tiles in which the app reads the places and what is around a point. What its map is drawn with. |
| `yelp`, `tripadvisor` | Ratings and reviews. |
| `accuweather` | The weather. |
| `grok` | Topo's answers, as a stream. |
| `transitous`, `valhalla`, `overpass` | Public transport, routes on foot and by bike, plans inside buildings: they need no key, and go by the server, which asks them in its own name. Of Overpass the app names an area, `area=<south,west,north,east>` with five decimals and 0.3° wide at most, and the server writes the one question the app has about it. |

Only what the apps ask is passed on. Each door has a list of paths, and each path the list of the parameters the apps
send with it (`RULES` in [`src/rules.ts`](src/rules.ts)):

- a path that is not on the list is 404 `not_found`; a known one asked the wrong way is 405 with `Allow`. A path is
  taken as it is written: with `..` in it, or a letter or a digit written as `%xx`, it is not on the list;
- a parameter that is not on the list, one that comes twice where the apps send it once, a value the apps never
  send, or a request without the parameter that says what it asks for is 400 `unknown_parameter`. Nothing is asked
  and nothing is counted;
- what a service takes at length is written by the server from what the apps say in a word. A way is asked of Esri
  with `stops=<lon,lat>;<lon,lat>…`, two to twelve points, and `travelMode=walk` when it is on foot: the server
  writes the stops Esri takes, each with a name in the language of `directionsLanguage` (`fr` or `en`), all of one
  way, and Esri's own way of walking. JSON in an address is also what the firewall of a host may take for an attack
  and stop before the server sees it;
- a parameter that looks like a key (`key`, `apikey`, `access_token`, `token`) is dropped and the server's own is
  added;
- where a parameter says how many are wanted (`maxLocations`, `size`), the server writes it again with the number it
  counted, which is never more than the apps ask for. A body is written again the same way, with what the apps put
  in it and nothing beside: the points whose height is asked of Esri, the line HERE is asked about (3,000 points at
  most), a search of TomTom (100 places at most), a way of Valhalla (twelve stops at most, by car, on foot or by
  bike), a conversation with Topo;
- of the headers, only TomTom is passed any, with what the apps say in them: `TomTom-Api-Version` (`2` or `3`),
  `Attributes` (`results` or `incidents`) and an `Accept-Language` of `fr` or `en`.

The answer is the service's own, with its type, 16 MB at most; a key that a service writes back is cut out of it. Where
an answer names photos, their addresses are replaced by paths of this site, `/api/photo/<seal>/<address>`, which only
fetch what a service named.

What a maker knows is one thing, its map another. The tiles the app reads (places, what is around a point, heights,
HERE's lines of public transport, TomTom's traffic) are passed on wherever the server has that maker's key. What only
a map that is drawn needs (its style, its signs and letters, its own tiles, its pictures from above) is passed on only
when the site draws that map (`maps` in `site.json`), and is 404 otherwise.

| Answer | When |
| --- | --- |
| 400 `unknown_parameter` | A parameter, or a value of one, that the apps do not send. |
| 429 `over_allowance` | The site has taken what it may of that service this month, or of what is given once. |
| 429 `over_day`, `Retry-After` | On a site open to all: nothing more of that service today, the site having had its day or this address its part of it. `Retry-After` is how long until the day turns (UTC). |
| 429 `too_many_requests`, `Retry-After` | On a site open to all: this address asks faster than a person does. |
| 503 `no_key` | The server has no key for that service. |
| 502 `{"error":"refused","status","detail"}` | The service refused: its own status, and what it said, without the key. A site open to all leaves `detail` out, which may name the account behind the key. Without `status`: an answer that could not be passed on. |
| 504 `timeout`, `unreachable` | The service did not answer. |
| 413 `body_too_large` | More than 512 kB was sent; 160 kB on a site open to all. |

What could not be sent is given back to the count. What was sent stays counted, answered or not: a service may have
worked on it.

To the services, the server names itself (`User-Agent`) and sends nothing of who asks: no cookie, no language of a
browser, no address. Cloudflare adds to what a Worker asks the name of the domain it runs under (`CF-Worker`), which
cannot be taken off. It would also name the address the request was made for (`CF-Connecting-IP`) to a host outside
its network, so the server writes that header itself, with the address Cloudflare gives for a Worker.

`GET /api/v1/usage` answers `{"products":[{"product","source","used","cap","once"}]}`: what was taken of each product
this month, and what the site may take (`cap`, or `null` when nothing holds it back); `once` marks what is given a
single time and not each month.

## A site open to all

A site with `"public": true` in `site.json` has no password and knows nobody. Of everything above it answers only this,
to anyone, and what [a browser and a phone](#a-browser-and-a-phone) ask when they are linked:

| Request | Answers |
| --- | --- |
| `GET /api/v1/map` | 200 `{token, services}` · 429 |
| `GET /api/v1/services` | 200 `{services}` |
| `GET /api/v1/usage` | 200, as above |
| `/api/maps/…`, `GET /api/photo/…` | as above |
| `POST /api/v1/spots` | 201 `{id}`: nothing is kept, and nobody is named as the sender |
| `GET /api/v1/spots/{id}/map` | 200 `{token}` for any id · 429 · 503 `no_key` |

The password, the sessions, the devices, the vault, the relay and its members are 404 there. `services` leaves out a
service the site takes nothing of (`caps`).

Anyone may ask, in a browser or from the app on a phone, but not from the page of another site: a request that carries
an `Origin` other than the site's, whatever its method, or a `Sec-Fetch-Site` other than `same-origin` or `none`, is
403 `wrong_origin`. The app on a phone sends neither.

The site takes in a day, of each product, a tenth of what it may take in a month, so that one bad day is not the end
of the month; of a service that stops a key for the day (Yelp, 500 a day), its share of that day if that is less. Past
it, 429 `over_day` until the next day (UTC).

Visitors are told apart by the address they ask from, an IPv6 network counting as one. Each may ask 300 times a minute,
and for 1,500 tiles and photos: past it, 429 `too_many_requests`, for a minute. Each may take in a day, of each
product, half of the site's day (a tenth of what is given once and never again, as Tripadvisor's answers), never more
than 1,500 nor less than 10, and the map itself (`GET /api/v1/map`) 100 times: past it, 429 `over_day`, as when the
site has had its own. An address is not a person, and the part is there so that one does not take the day from all
the others. A visitor is counted one for each time they asked, even for what could not be sent, so that asking for
what never comes has an end too.

The count of a visitor is kept under a number made from their address and a secret of the day. Both are deleted the day
after, whether or not anyone comes.

What is asked of Topo is cut down to a conversation in words and the tools the app answers itself: no picture, no file,
nothing xAI would fetch or run on its own. Its answers are cut to 1,000 tokens.

The phone app built to ask through such a site (`relay` in `local.properties`) sends it the requests listed in
[`testdata/relay.json`](../testdata/relay.json). The tests of the app write that list and those of the site hold each
of its lines against the rules, so that neither side changes alone.

## A browser and a phone

On a site open to all, a browser and the phone app can be linked without the site knowing either of them. The browser
shows a code and the phone reads it with its camera. From then on the saved places are the same on both, and the
browser can send the phone a place or a way. What the two keep at the site is sealed with a key the site never has. A
site does this when `pairings` in `site.json` is above 0; elsewhere all of it is 404.

**The code.** The browser makes a key pair on P-256, which it can use and not read. The code is its public point
written short (SEC 1, 33 bytes) in base64url, 44 characters, and what the page draws as a QR code is
`https://<host>/#pair:<code>`. The site is never given the code: it knows a pairing by `id`, HKDF-SHA256 of the code's
33 bytes (a salt of 32 zero bytes, info `beyondmaps/v1/pairing/id`, 16 bytes) in base64url. The app reads the code from
its own screen (Yours, Link a browser) and nowhere else: opened as a page, by the camera of a phone, the link only
says where to read it from. Before it does anything, the app names the site of the code and asks.

**The key.** The phone makes a pair of its own and sends its public point whole (65 bytes, 87 characters). Both then
have the same secret (ECDH), and from it, with SHA-256(code ‖ the phone's point) as the salt:

- `key`: HKDF-SHA256, info `beyondmaps/v1/pairing/key`, 32 bytes, with which the two seal;
- `check`: HKDF-SHA256, info `beyondmaps/v1/pairing/check`, 4 bytes read as one number, the high byte first, modulo
  10,000 and written as four digits.

Sealing is the vault's, AES-256-GCM with a random 12-byte IV and the tag appended, the additional data being
`beyondmaps/v1/pairing/<id>/<name>`.

**The digits.** The phone shows `check` and the person types it in the browser, which gives them three tries. Until
then nothing is shared: only after the right digits does the browser keep the key and write `browser`, and only after
opening `browser` does the phone write its places. The code can be photographed off a screen, and whoever reads it
first is the phone of the pairing: the digits are what ties the browser to the phone in the person's hand, since
another phone shows its digits to someone else. A second phone is answered 409 `taken` and shows none.

| Request | Who | Answers |
| --- | --- | --- |
| `PUT /api/v1/pairings/{id}` `{tokenHash}` | a browser | 201 `{expiresAt}` · 200 asked again · 400 `invalid_pairing` · 409 `pairing_exists` · 429 `too_many_pairings` · 503 `full` |
| `POST /api/v1/pairings/{id}/phone` `{key, tokenHash, hello}` | a phone | 201 `{}` · 400 `invalid_pairing` · 404 · 409 `taken` |
| `GET /api/v1/pairings/{id}` | either | 200 `{phone, expiresAt, items, sent}` · 401 · 404 |
| `DELETE /api/v1/pairings/{id}` | either | 204 · 404 |
| `GET /api/v1/pairings/{id}/items/{name}` | either | 200 `{rev, iv, ct, updatedAt}` · 404 |
| `PUT /api/v1/pairings/{id}/items/{name}` `{baseRev, iv, ct}` | either | 200 `{rev}` · 400 `invalid_item` · 409 `newer` `{rev}` · 409 `not_paired` · 413 |
| `POST /api/v1/pairings/{id}/sent` `{iv, ct}` | the browser | 201 `{n}` · 400 `invalid_item` · 409 `not_paired` · 413 |
| `GET /api/v1/pairings/{id}/sent` | the phone | 200 `{sent: [{n, iv, ct, at}]}` |
| `DELETE /api/v1/pairings/{id}/sent/{n}` | the phone | 204 |

Each side makes a token of 43 base64url characters and gives the site its hash (`tokenHash`, SHA-256 in base64url) when
it comes; from then on it sends the token itself as `Authorization: Bearer`. A request without one is 401; a token the
pairing does not know, or the wrong side's, is 404. In the state, `phone` is `null` until a phone has read the code,
then `{key, hello: {iv, ct}}`; `expiresAt` is until when the code waits; `items` gives `{rev, updatedAt}` by name;
`sent` is how many things wait for the phone.

What is sealed, each under its own name:

- `hello`, with the phone's point: `{"v":1,"name"}`, how the phone calls itself;
- `browser`, an item: `{"v":1,"name"}`, how the browser calls itself (`Firefox · macOS`). It is written once, when the
  digits were right;
- `places`, an item: as the vault's `places`, and merged the same way;
- `sent`, each thing the browser sends: `{"v":1,"at","k":"place","n","p":[lat,lon]}` or
  `{"v":1,"at","k":"route","m","f"?:{"n","p"},"to":{"n","p"}}`, `m` being `drive`, `transit`, `walk` or `cycle` and
  `at` when it was sent, in epoch milliseconds by the browser's clock. A way is sent by its two ends and the phone
  works it out again; without `f` it starts where the phone is, and nothing says where the browser was.

Nothing is pushed to a phone: the app asks while it is looked at, opens the last thing sent and keeps the others with
its recent searches, then says it took them. It opens a sending once, whatever the site gives again, by the `at` of
those it took; never over a trip being followed, which it waits the end of; and it reads one as it reads a link, a
name cut to 200 characters and a point within the earth, leaving out what is not right.

A code waits 10 minutes for a phone. A pairing whose browser never wrote `browser` is forgotten after an hour, on both
sides; one that neither side used for 90 days, with what it kept. Ten things wait for the phone at most, the oldest
giving way, for 7 days, each 24 kB at most; an item is 256 kB at most. An address may show 20 codes a day, counted as
its other requests are, and the site holds `pairings` pairings at a time (503 `full`).

The site sees the id, the two hashes, the phone's point, and sealed data with its size and its times. It serves the
page the browser runs, and is trusted for that as any site is for its pages: what it keeps, it cannot read.

The phone asks the requests listed in [`testdata/pairing.json`](../testdata/pairing.json), which the tests of the app
write and those of the site put to it, as `relay.json` above. `test/vectors.json` holds a pairing's known answers
(`pairing`), and [`testdata/qr.json`](../testdata/qr.json) codes as the site draws them, which the app's tests read
back.
