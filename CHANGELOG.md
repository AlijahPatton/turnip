# turnip updates

Each version here becomes a GitHub release with the APK attached. The newest is at the top.

## 0.5.0

Calls, video, screen sharing, turnip's own emoji and stickers, sound packs, a photo editor and themes. This is the biggest update yet, and the app download is much bigger because of it.

**Calls and video**
- Call a friend from your DM: the phone and camera buttons at the top of the chat.
- Incoming calls ring with turnip's ringtone and show a full call screen, even on the lock screen.
- During a call: mute, camera on or off, flip camera, speaker, and share your screen.
- Voice channels now have video too: turn on your camera or share your screen, and everyone in the channel sees it.
- Video goes straight between phones, so it doesn't use the server's daily limit.
- New settings > calls and video: who can call you, start with camera off, front or back camera, video quality.

**turnip emoji**
- Every emoji now shows in turnip's own 3D style (Fluent Emoji), the same on every phone. Turn it off in settings > chat.
- A new emoji picker with categories, search and your recent emoji.

**Sticker packs**
- Six moving sticker packs come with the app: turnip faces, critters, snack time, hearts and hands, party and play, and sky and space.
- They work in every DM and server, and they move in chat (settings > appearance > moving stickers).

**Sounds**
- Four sound packs: turnip, bubbles, retro and chimes, or no sounds.
- Sounds for new messages, mentions, sending, people joining or leaving voice, and ringing.
- New settings > sounds with a preview of each sound and a volume choice.

**Photo editor**
- Edit a picture before you send it, or before you set it as your profile picture, banner, server icon, emoji or sticker.
- Crop (free, square or banner shape), rotate, flip, 8 filters, brightness, contrast and colour, drawing, text, and emoji or stickers on top. Undo any step.
- Turn it off in settings > chat if you'd rather send pictures straight away.

**Themes and animated backgrounds**
- 8 app themes: dark grey, pure black, midnight blue, forest, plum, ocean, rose and sand.
- Profiles and servers can have an animated background: the banner's colours and pattern drift slowly.
- A new banner pattern: aurora.

**Licenses**
- Fluent Emoji (MIT, Microsoft), emoji-datasource (MIT), WebRTC (BSD) and stream-webrtc-android (Apache 2.0) are listed in settings > about, and their full license texts come with the app.

## 0.4.0

A big one: make turnip yours, run your server your way, and a lot more settings.

**Customize your profile**
- New "customize my profile" page with a live preview of your profile card and account bar.
- Pick a banner picture, or build one from two colours and a pattern (stripes, dots, waves, grid and more).
- Add pronouns, a longer bio and a picture colour.
- Profiles and the account bar are turnip grey until you change them. "Reset to turnip grey" puts it back.

**Profiles**
- Profiles now open as a turnip sheet with your banner, badges, roles in the server you're in, and when you joined turnip.
- Badges: turnip owner, staff, supporter, bug hunter, artist and tester.
- The turnip owner account, @alijahpatton, has a purple crown. Server owners have a yellow one.

**Server looks**
- Every new server gets its own random banner colours and pattern. Change it any time in server settings > looks.
- Servers can have a banner picture, shown at the top of the channel list.

**Server settings**
- A full settings menu: overview, looks, invites, roles, @everyone permissions, members, bans, emojis, stickers, channels, moderation, welcome message, explore listing and the audit log.
- Roles with colours, order, "show separately" and 16 permissions, including administrator.
- Time members out, kick or ban them with a reason, and unban them later.
- Up to 50 custom emojis and 20 stickers per server.
- Moderation: verification levels, blocked words and NSFW marking.
- A welcome pop-up with your server rules for new members.
- Slow mode, read-only and NSFW per channel, and channels can be moved up and down.
- Hand your server to someone else with "transfer ownership".

**Invite links**
- Make custom invite links with your own name, an expiry time and a limit on uses.
- Links look like turnip://invite/your-name. Tap one in chat to see a join pop-up.
- The server checks every invite, so expired or used-up links stop working.

**Explore rules**
- To go on explore, a server needs at least 5 members, has to be at least a week old, can't be NSFW, and needs a description, an icon, server rules and a verification level of low or higher.
- Server settings > explore shows a checklist of what's still missing.

**Chat**
- Use your server's emojis with :name:, and send stickers from the new emoji and sticker picker.
- Messages that are only emoji show bigger.
- Names show in their top role's colour.
- Moderators with "delete other people's messages" can remove messages.

**Pop-ups and notifications**
- turnip's own pop-ups and message banners instead of Android's.
- Choose where they show, how long they stay and whether they buzz.
- Quiet hours, and mute any server or channel.

**Transitions**
- turnip's own screen, pop-up and sheet animations instead of Android's.
- Settings > appearance > screen animations: turnip, quick fades or off.

**More settings**
- Appearance: banners, role colours and badges on or off.
- Chat: server emojis, big emoji, stickers and tappable invite links.
- Advanced: developer mode (copy ids) and clearing saved emojis, stickers and banners.

**Safety**
- The server address is no longer shown anywhere in the app, and it's kept out of the build logs.
- The server now checks every request: you have to be signed in, actions are limited per minute, and every change is checked against your roles.
- Nobody else can sign up as @alijahpatton.

## 0.3.1

turnip now uses its real logo.

**Logo**
- The new turnip logo is on the welcome screen, the sign-in cards, the home header and Settings > about.
- It's the slab "turnip" wordmark with the underline that joins the p, and the turnip beside it.
- With color mode on, the underline turns purple and the turnip is purple and green. With it off, the whole logo is white.
- The logo is drawn sharp at every size.

**Fixes**
- Settings > about no longer shows a second, separate turnip above the logo.
- The sign-in cards no longer show the turnip twice.

## 0.3.0

turnip now has a real server, so you can chat with people on other phones.

**Chat between phones**
- turnip connects to its own server on Cloudflare by itself. No address to type.
- Friends, friend requests, DMs, servers and voice now work between phones, not just on one phone.
- Pictures you send are kept on the server, so they still show after you reopen a chat.
- You can still point the app at another server from the welcome screen or Settings > connection.

**Servers**
- Make your own server with the + on the left, or join one with an invite code.
- Explore public servers and join with one tap.
- Text and voice channels, with topics.
- Server settings for owners: name, description, icon, color, public or private, channels, members, kick and ban, new invite code.

**Voice**
- Voice channels with mute, deafen and speaker.
- A ring shows who's talking.
- Noise suppression, echo cancelling and auto volume, each with its own switch.
- Silence isn't sent, which saves data.

**Messages**
- Reply, edit, delete and copy messages.
- Send pictures and emoji.
- **Bold** text and @mentions, including @everyone.
- See when someone is typing.
- Notifications for DMs, mentions and friend requests.

**Look and feel**
- Color mode: on gives the purple-and-green look and the color app icon; off gives black and white and the white turnip icon.
- New app icon from the turnip SVG, in square, round and adaptive shapes.
- New fonts: Atkinson Hyperlegible for text, JetBrains Mono for details, Fira Code for the turnip logo.
- All icons are now Material Symbols Rounded, at the same size everywhere.

**Settings**
- Eight sections: account, appearance, chat, notifications, privacy, voice, connection and about.
- Appearance: color mode, pure black theme, text size, compact mode, round or square avatars, reduce motion.
- Chat: Enter to send, typing indicator, pictures, delete confirmation, "(edited)" labels, 24-hour time.
- Privacy: who can send you friend requests and DMs, blocked people.
- Account: profile picture, name, bio, color, security question, new key, log out everywhere, delete account.

**Not yet**
- Video and screen share.
- Voice and notifications work while turnip is open or running in the background.

## 0.2.0

Built inside the repo only, never released. Its changes are part of 0.3.0.

## 0.1.0

The first build: sign up with a username and security key, home screen, friends tabs and chat on one phone.
