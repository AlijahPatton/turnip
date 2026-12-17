# turnip

experience discord in a new and safe way.

A native Android app written in Kotlin (no WebView, no HTML), built from the turnip Canva design, plus a small server so phones can talk to each other.

## The app

- **Accounts:** username only (no email, phone or ID). A 33-character key is shown once at sign-up; a security question can give you a new one.
- **Home:** side rail with home, your servers, explore, add a server and settings. Tabs for all, currently online, currently offline, friends, requests sent and received.
- **Friends and DMs:** friend requests, block and unblock, profiles with a name, bio, picture and color.
- **Servers:** create or join by invite, explore public servers, text and voice channels, server settings (name, description, icon, color, channels, members, invites).
- **Chat:** replies, edits, deletes, pictures, @mentions, emoji, typing line.
- **Voice:** voice channels with mute, deafen, speaker and a speaking ring.
- **Settings:** account, appearance (color mode, black theme, text size, compact mode, avatar shape, reduce motion), chat, notifications, privacy, voice, connection, about.
- **Color mode:** on gives the purple-and-green look and the color app icon; off gives the black-and-white look and the white turnip icon.

Fonts: Atkinson Hyperlegible, JetBrains Mono and Fira Code (logo), under the SIL Open Font License.
Icons: Material Symbols Rounded, under the Apache License 2.0. See `licenses/`.

## The server

`server/` is a Node.js WebSocket server (`/ws`). It keeps data in Postgres when `DATABASE_URL` is set, otherwise in a JSON file under `server/data/`.

    cd server
    npm install
    node server.js        # listens on $PORT, default 8080
    node test.js          # end-to-end checks

`render.yaml` describes a free Render web service for it. Use a free Postgres (for example Neon) through `DATABASE_URL` so accounts survive restarts.

In the app, set the server address on the welcome screen (the server button) or in Settings > connection.

## Build

The **build turnip apk** workflow builds `app-debug.apk` under the run's Artifacts.
Locally, with the Android SDK: `./gradlew assembleDebug`.

Requires JDK 17. minSdk 23 (Android 6.0), targetSdk 34.

## Not built yet

Video and screen share. Voice and notifications work only while the app is open or running in the background.
