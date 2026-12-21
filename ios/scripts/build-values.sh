#!/bin/sh
# Gives the app what its build is made with, as the Android build is given it (app/build.gradle.kts): the keys of the
# folder of keys, `relay`, `maps` and `tripadvisor.spent` of local.properties, and the addresses of gradle.properties.
# Xcode runs it at the end of each build, on the Info.plist of the app it has just made. Nothing of it is printed.
set -eu

root="$SRCROOT/.."
plist="$TARGET_BUILD_DIR/$INFOPLIST_PATH"

# The value of a line `name=value` of a file; empty without one.
property() {
    [ -f "$1" ] || return 0
    awk -v name="$2" 'index($0, name "=") == 1 { value = substr($0, length(name) + 2) } END { gsub(/^[ \t]+|[ \t\r]+$/, "", value); printf "%s", value }' "$1"
}

# The folder of the key files, one service each: mapbox.api, here.api and so on (README.md, "Keys").
keys="${KEYS_DIR:-$(property "$root/local.properties" keys.dir)}"
[ -n "$keys" ] || keys="keys"
case "$keys" in /*) ;; *) keys="$root/$keys" ;; esac

# The first line of a key file that is neither blank nor a comment; empty without one, and its service is off.
key() {
    if [ ! -f "$keys/$1" ]; then
        echo "warning: BeyondMaps: no $1 in $keys, its service will be off" >&2
        return 0
    fi
    line=$(sed -e '1s/^\xEF\xBB\xBF//' -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' "$keys/$1" | grep -v '^#' | grep -m 1 . || true)
    case "$line" in
        *[!A-Za-z0-9._-]*) echo "error: $1 holds characters no key has" >&2; exit 1 ;;
        your_*) line="" ;;
    esac
    printf '%s' "$line"
}

# A site that asks the services in the app's place (`relay=https://maps.example.org`): the web version of this project.
relay="${RELAY:-$(property "$root/local.properties" relay)}"
relay="${relay%/}"
case "$relay" in
    "" | http://localhost | http://localhost:* | http://127.0.0.1 | http://127.0.0.1:*) ;;
    https://*[/?#@]* | https://) echo "error: local.properties: relay is the address of a site over TLS, with nothing after its name, as in relay=https://maps.example.org" >&2; exit 1 ;;
    https://*) ;;
    *) echo "error: local.properties: relay is the address of a site over TLS, as in relay=https://maps.example.org" >&2; exit 1 ;;
esac

# The base maps this build offers, in the order of `maps` in local.properties: all four without it, and through a site
# Mapbox's alone, whose tiles the map fetches by itself.
maps="${MAPS:-$(property "$root/local.properties" maps)}"
maps=$(printf '%s' "$maps" | tr -d ' ')
if [ -z "$maps" ]; then
    if [ -z "$relay" ]; then maps="Mapbox,Here,TomTom,Esri"; else maps="Mapbox"; fi
fi
for name in $(printf '%s' "$maps" | tr ',' ' '); do
    case "$name" in
        Mapbox | Here | TomTom | Esri) ;;
        *) echo "error: local.properties: maps names \"$name\", which is none of Mapbox, Here, TomTom, Esri" >&2; exit 1 ;;
    esac
done
if [ -n "$relay" ] && [ "$maps" != "Mapbox" ]; then
    echo "error: local.properties: with relay, maps is Mapbox alone, or left out" >&2
    exit 1
fi

# An address the settings of the app link to: none, or one over TLS.
address() {
    value="${2:-$(property "$root/gradle.properties" "$1")}"
    case "$value" in
        "" | https://*) ;;
        *) echo "error: gradle.properties: $1 is either left empty or an address that starts with https://" >&2; exit 1 ;;
    esac
    case "$value" in
        *[[:space:]\"\'\\]*) echo "error: gradle.properties: $1 has a space or a quote in it" >&2; exit 1 ;;
    esac
    printf '%s' "$value"
}

# Whoever has the app can read Mapbox's token in it: a public one (pk.), never a secret one.
mapbox=$(key mapbox.api)
case "$mapbox" in sk.*) echo "error: mapbox.api holds a secret token (sk.): an app is given a public one (pk.)" >&2; exit 1 ;; esac

# A key of another service: none in a build that asks through a site, whatever the folder of the keys holds.
held() {
    if [ -z "$relay" ]; then key "$1"; fi
}

set_value() {
    plutil -replace "$1" -string "$2" "$plist"
}

spent=$(property "$root/local.properties" tripadvisor.spent)
case "$spent" in "" | *[!0-9]*) spent=0 ;; esac
[ "$spent" -le 1000 ] || spent=1000

set_value BuildMapboxToken "$mapbox"
set_value BuildHereKey "$(held here.api)"
set_value BuildTomTomKey "$(held tomtom.api)"
set_value BuildEsriKey "$(held arcgis.api)"
set_value BuildTripadvisorKey "$(held tripadvisor.api)"
set_value BuildYelpKey "$(held yelp.api)"
set_value BuildGrokKey "$(held grok.api)"
set_value BuildAccuWeatherKey "$(held accuweather.api)"
set_value BuildMaps "$maps"
set_value BuildRelay "$relay"
set_value BuildTripadvisorSpent "$spent"
set_value BuildSourceURL "$(address source.url "${SOURCE_URL:-}")"
set_value BuildFundingURL "$(address funding.url "${FUNDING_URL:-}")"
