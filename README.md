# turnip

experience discord in a new and safe way.

A native Android app written in Kotlin (no WebView, no HTML), built from the turnip Canva design, plus a small server so phones can talk to each other.

**Latest: turnip 0.8.0** (on the Releases page). It has text chat, servers, **voice and video calls, and screen sharing**, **video messages, voice messages and files** locked on your phone, **bots** (official ones and ones you make) with PDF manuals, reactions, polls, pins and Twemoji.

## The app

- **Accounts:** username only (no email, phone or ID). A 33-character key is shown once at sign-up; a security question can give you a new one.
- **Home:** side rail with home, your servers, explore, add a server and settings. Tabs for all, currently online, currently offline, friends, requests sent and received.
- **Friends and DMs:** friend requests, block and unblock, profiles with a name, bio, picture and color.
- **Servers:** create or join by invite, explore public servers, text and voice channels, server settings (name, description, icon, color, channels, members, invites).
- **Chat:** replies, edits, deletes, pictures, @mentions, emoji, typing line, reactions, polls, pins, forwarding, saved messages, and search through the whole chat.
- **Videos, voice messages and files:** send them in any chat. Each one is locked on your phone with keys only the people in that chat have, so the server stores only scrambled files it can't open. People in the chat can watch, download, forward and react. Videos are shrunk to 480p and up to 3 minutes; files up to 15 MB. People who join later or sign in on a new phone get the key from someone who already has it, the next time that person opens turnip.
- **Bots:** four official bots (turnip, Turns for server setup, Sprout for levels, Radish for fun), a Discover page, and bots anyone can make with commands, keyword replies and a welcome message, no code needed. A bot does nothing until you authorize it, and in servers it only gets the permissions you pick. Every bot has a PDF manual; `/manual-setup` brings it back, and `/manual-setup @botname` picks one when there's more than one bot. Type `/` in a chat to see the commands.
- **Error messages:** clear turnip messages for no internet, too many requests, the server being down, uploads that fail or are too big, and being signed out, with a try again button where it helps.
- **Safety:** report messages, accounts and servers to the turnip owner; community guidelines at sign-up.
- **Video calls:** voice and video calls between friends, from the call and camera buttons at the top of a DM. Switch between the front and back camera, mute, turn the camera off and on.
- **Screen sharing:** share your phone's screen in a call or a voice channel (Android asks you to allow it each time).
- **Voice channels:** talk in a server's voice channels with mute, deafen, speaker and a speaking ring, and turn on your camera or share your screen there too.
- **In calls:** a small window when you leave the app, your phone's sound shared with your screen, a volume slider for each person, push to talk, noise suppression.
- Calls go phone to phone with WebRTC, so the server only sets them up and never sees the video.
- **Emoji and stickers:** every emoji shown as Twemoji, the same on every phone (even while typing), and six moving sticker packs built in.
- **Photo editor:** crop, rotate, filters, adjustments, drawing, text and stickers before sending or setting a picture.
- **Settings:** account, appearance (color mode, 8 themes, animated backgrounds, text size, compact mode, avatar shape, reduce motion), chat, notifications, privacy, voice, connection, about.
- **Color mode:** on gives the purple-and-green look and the color app icon; off gives the black-and-white look and the white turnip icon.

Fonts: Atkinson Hyperlegible, JetBrains Mono and Fira Code (logo), under the SIL Open Font License.
Icons: Material Symbols Rounded, under the Apache License 2.0.
Emoji: Twemoji, CC-BY 4.0 (Twitter, Inc. and contributors, jdecked/twemoji). Sticker art: Fluent Emoji by Microsoft, MIT License. Emoji names: emoji-datasource, MIT License.
Calls: WebRTC (BSD 3-Clause) through stream-webrtc-android (Apache License 2.0). Video shrinking: AndroidX Media3 (Apache License 2.0). See `licenses/`.
`tools/build_art.py` and `tools/twemoji/` rebuild the emoji and sticker files.

## The server

`server/` holds the chat server. `core.js` is the chat logic, shared by two ways to run it:

- **Cloudflare (what turnip uses):** `worker.js` runs it as a Cloudflare Worker on the free plan. One Durable Object keeps every connection and stores accounts, servers and messages in its own SQLite storage. The **deploy turnip server** workflow puts it online at `https://turnip-server.<your-name>.workers.dev` on every push to `server/`, once the repo has the `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` Actions secrets. The APK build then fills that address into the app.
- **Node.js:** `node server.js` for testing on a computer (data in `server/data/`, or Postgres with `DATABASE_URL`).

Checks: `node test.js` tests the Node version. `WRANGLER=node_modules/.bin/wrangler node test.js` tests the Cloudflare version locally.

The free plan allows about 100,000 requests a day. Chat uses very little of that. Voice is the heavy part: each person talking sends about 17 messages a second, and Cloudflare counts 20 of them as one request, so a day allows roughly 30 hours of talking in total across everyone (silence isn't sent).

You can also type any server address in the app: the server button on the welcome screen, or Settings > connection.

## Build

The **build turnip apk** workflow builds the APK on every push. When `versionName` in `app/build.gradle.kts` goes up, it also publishes a GitHub release named after the version, with the APK attached and that version's notes from `CHANGELOG.md`.
Locally, with the Android SDK: `./gradlew assembleDebug`.

Requires JDK 17. minSdk 23 (Android 6.0), targetSdk 34.

## Calls and the relay

Calls connect phone to phone using Cloudflare's and Google's public STUN servers. A few strict networks block that. For those, the server can hand out Cloudflare TURN relay addresses: make a TURN key in the Cloudflare dashboard (Realtime > TURN), then add `TURN_KEY_ID` and `TURN_KEY_TOKEN` as Actions secrets. The deploy workflow passes them to the Worker. Cloudflare's first 1,000 GB a month of relay traffic is free, then $0.05 per GB.

## Not built yet

- Calls, voice and notifications work only while turnip is open or running in the background. A call can't ring a phone where turnip is fully closed.
- Bots made on turnip can only reply with text they were given. They can't run code or reach other websites.
- Handing older file keys to new people trusts the server to say who is in a chat. Someone who took over the server could ask phones for keys.
- A few strict networks block phone-to-phone calls until the TURN relay above is set up.
