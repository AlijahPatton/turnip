# turnip

experience discord in a new and safe way.

A native Android app written in Kotlin (no WebView, no HTML), built from the turnip Canva mockup.

## What works

- **Welcome:** moving sound-wave background, wordmark, sign up / log in.
- **Sign up:** username only (no email, phone or ID) plus the terms checkbox.
- **Security key:** a 33-character key shown once, with copy and download. Continue unlocks after you save it.
- **Security question:** picked after sign up; answering it later gives you a new key.
- **Log in:** username + key, with "forgot your key?".
- **Home:** side rail (home, profile, explore, add friend, settings), tabs for Currently Online, Currently Offline, Friends, Requests Sent and Received, and the yellow profile card with a mute toggle.
- **Chat:** one-to-one messages. The built-in "turnip" helper friend replies so you can try it.
- **Settings:** display name, security question, log out, delete account.

## Privacy

turnip asks for no Android permissions. The key is never stored, only a salted SHA-256 hash.
Everything is kept in the app's private storage on the phone.

## What it doesn't do yet

There's no server yet, so messages and friend requests only reach accounts made on the same phone.
Real chatting between phones needs a backend; that's the next step.

## Build

Push to GitHub and the **build turnip apk** workflow builds `app-debug.apk` as a download under the run's Artifacts.
Locally, with Android Studio or the Android SDK: `./gradlew assembleDebug`.

Requires JDK 17. minSdk 23 (Android 6.0), targetSdk 34.

Fonts: Poppins and Space Mono, both under the SIL Open Font License (see `licenses/`).
