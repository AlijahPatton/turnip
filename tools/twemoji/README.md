# Twemoji for turnip

Rebuilds `app/src/main/assets/emoji/*.webp` (160 px, lossless) from Twemoji.

    npm install @twemoji/svg@15.0.0 emoji-datasource-twitter@16.0.0 @resvg/resvg-js@2.6.2
    mkdir png webp
    node render.js ../../app/src/main/assets/emoji.tsv png 160
    python3 towebp.py png webp
    cp webp/*.webp ../../app/src/main/assets/emoji/

`render.js` draws each emoji's SVG from @twemoji/svg (jdecked/twemoji 15). The few newer emoji with no SVG there
come from emoji-datasource-twitter's 64 px pictures. Twemoji graphics are CC-BY 4.0, see `licenses/CC-BY-4.0-twemoji.txt`.
