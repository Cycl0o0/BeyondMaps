#!/bin/sh
# What a build of the Release workflow is given: local.properties and the folder keys/, which git leaves out and which
# the Gradle build of the phone and watch apps reads, as does the iOS app's (ios/scripts/build-values.sh). The secrets
# and variables come from the environment (README.md, "Releases"); "build" tells the workflow whether to build at all.
set -eu
: > local.properties
if [ "$VARIANT" = open ]; then
    echo "build=true" >> "$GITHUB_OUTPUT"
    exit 0
fi
if [ -z "${MAPBOX_TOKEN:-}" ]; then
    echo "::notice::No MAPBOX_TOKEN among the secrets of this repository: the \"ready\" build is left out."
    echo "build=false" >> "$GITHUB_OUTPUT"
    exit 0
fi
case "$MAPBOX_TOKEN" in
    pk.*) ;;
    *) echo "::error::MAPBOX_TOKEN has to be a public token (pk.): an app can only be given one of those."; exit 1 ;;
esac
mkdir -p keys
# A key that is put in an app can be read out of it by anyone who has the file. Mapbox's public token is made for that,
# and is the only one written when RELAY_URL names a site: the app asks the rest through it, and the site keeps the
# other keys (web/README.md, "A site open to all").
key() { if [ -n "$2" ]; then printf '%s\n' "$2" > "keys/$1.api"; fi; }
key mapbox "$MAPBOX_TOKEN"
echo "maps=Mapbox" >> local.properties
if [ -n "${RELAY_URL:-}" ]; then
    echo "relay=${RELAY_URL%/}" >> local.properties
else
    # Without a site, the other keys this repository was given go into the app.
    key here "${HERE_KEY:-}"
    key tomtom "${TOMTOM_KEY:-}"
    key arcgis "${ESRI_KEY:-}"
    key yelp "${YELP_KEY:-}"
    key tripadvisor "${TRIPADVISOR_KEY:-}"
    key accuweather "${ACCUWEATHER_KEY:-}"
    key grok "${GROK_KEY:-}"
fi
echo "build=true" >> "$GITHUB_OUTPUT"
