# CelphoneOFF

Leave your Android phone at home and keep WhatsApp going from a dumbphone, by email.

CelphoneOFF runs on the phone that stays at home (here a Galaxy A15). It uses the **official WhatsApp app**, so no unofficial WhatsApp client is involved:

- **WhatsApp → Nokia:** new messages are emailed to the Nokia, one email per chat (subject `WA: <chat name>`). Voice notes are attached as `.ogg` and/or `.m4a`, and photos as small `.jpg` files.
- **Nokia → WhatsApp:** reply to that email from the Nokia. The app reads the reply, opens WhatsApp, types it and presses Send. Attachments in your reply, such as a photo or a voice recording, are sent too.

One-to-one chats are always forwarded. Groups are forwarded only if you tick them in the app.

## How it works

| Direction | How |
| --- | --- |
| Incoming | Reads WhatsApp's notifications (full message text, works with the screen off). Voice notes and photos are picked up from WhatsApp's media folder. |
| Outgoing, text | Uses the notification's quick-reply when the chat still has one, with the screen off. Otherwise it wakes the screen and uses WhatsApp itself. |
| Outgoing, files | Shares the file to WhatsApp and presses Send through Accessibility. |
| Finding the chat | Contacts with a phone number open directly. Groups and other names are found with WhatsApp's search. |

## Setup

### 1. Two email accounts
- **Relay account:** the A15 signs in to it. It needs **2-Step Verification** turned on. Then create an **app password** at https://myaccount.google.com/apppasswords and keep the 16 letters.
- **Nokia account:** set it up in the Nokia's Email app.

### 2. Install the app on the A15
Download `CelphoneOFF.apk` from the **Releases** page of this repository (the release called "Latest build") and open it. Allow installing from your browser if Android asks.

### 3. Give the permissions
Open CelphoneOFF and tap **Open** next to each ❌ item:
- Notification access
- Accessibility
- All files access
- Display over other apps
- Battery: unrestricted
- Contacts
- Show notifications
- Screen lock set to **None** or **Swipe** (a PIN stops the app from using the screen)

Android blocks Accessibility and Notification access for apps installed from a file. If the switch is greyed out, go to **App info → ⋮ → Allow restricted settings**, then try again.

### 4. WhatsApp settings
In WhatsApp: **Settings → Storage and data → Media auto-download**. Turn on photos and audio for Wi-Fi, so voice notes and photos are saved and can be forwarded.

### 5. Fill in and start
Fill in the relay email, app password and the Nokia's email. Tap **Send a test email to the Nokia**, reply to it from the Nokia, then tap **Start relay**. A reply to the test email comes back saying what the relay received.

## Using it from the Nokia

- **Answer a chat:** reply to its email. Write above the line `--- Reply above this line ---`.
- **Start a new chat:** write a new email to the relay address with the subject `WA: <WhatsApp name>` or `WA: <phone number>`.
- **See your chats:** send an email with the subject `WA: LIST`.
- If a message can't be delivered, you get an email saying why.

## Building

GitHub Actions builds the app on every push. Each build on `main` replaces the **Latest build** release. The app is signed with a fixed key (`app/debug.keystore`), so new builds install over old ones.

Made by Salgarellius Catholic Games with the help of AI.
