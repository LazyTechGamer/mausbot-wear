# MausBot Wear: chat with your OpenMausBot bots from a Wear OS watch

A small **Wear OS watch app** plus a **phone helper app** for [OpenMausBot](https://github.com/milind-soni/OpenMausBot).
Pick any of your bots on the watch, then dictate or type a message, check it, send it, and read or listen to the reply.
You can also see recent conversations and switch between a **Chat** view and a **Cards** view. Approval requests show up as read-only cards.

![Watch screens: start, bot list, chat, cards, reply](docs/screenshots/overview.png)

*Screens from the Wear OS emulator with the app's built-in demo data. No real account is shown.*

- **Watch app** (`watch-app/`, version 1.6): Wear OS 3+ (Android 11+), for example a Pixel Watch.
- **Phone helper** (`phone-helper/`, version 1.7): Android 8+ phone paired with the watch.
- Plain Android framework code with no Gradle. The build script calls `aapt2`, `javac`, `d8` and `apksigner` directly.
- No servers of its own and no cloud service. Everything runs over **your own Tailscale network** to **your own OpenMausBot**.

---

## Contents

1. [How it works](#1-how-it-works)
2. [What you need](#2-what-you-need)
3. [Server setup: expose OpenMausBot on your tailnet](#3-server-setup-expose-openmausbot-on-your-tailnet)
4. [Build the two apps](#4-build-the-two-apps)
5. [Install the phone helper](#5-install-the-phone-helper)
6. [Install the watch app (wireless adb)](#6-install-the-watch-app-wireless-adb)
7. [Pair the helper with OpenMausBot](#7-pair-the-helper-with-openmausbot)
8. [Using it](#8-using-it)
9. [Optional: MausBot classic (single bot with a Bot API key)](#9-optional-mausbot-classic-single-bot-with-a-bot-api-key)
10. [Troubleshooting](#10-troubleshooting)
11. [Security notes](#11-security-notes)
12. [Updating and uninstalling](#12-updating-and-uninstalling)

---

## 1. How it works

```
 Watch (MausBot)  ──Bluetooth / Wear Data Layer──▶  Phone (MausBot Helper)  ──Tailscale HTTPS──▶  PC (OpenMausBot)
                                                     holds the paired session                      :8799 app server
                                                     talks to fixed routes only                    :8800 Bot API (/hooks/api/)
```

- When the watch is connected through the phone, its traffic doesn't go through the phone's VPN, so the watch **can't reach a Tailscale-only address on its own**.
  The watch therefore sends each request over the Wear Data Layer to the **phone helper**, and the helper makes the HTTPS call over the phone's Tailscale.
- Google Play services only delivers Data Layer messages between apps with the **same package name and the same signing key**.
  You must sign **both apps with the same key** (the build script does this).
- The helper holds a **"Chat and approvals only"** OpenMausBot session. It's stored encrypted with the Android Keystore and never sent to the watch.
  The watch can only ask for a fixed list of operations: bot list, messages, job status, new thread, send. It can't choose any other route or host.

## 2. What you need

| Item | Notes |
|---|---|
| A PC running **OpenMausBot** | The desktop app. It serves the app server on `127.0.0.1:8799` and the Bot API webhook receiver on `127.0.0.1:8800`. |
| **Tailscale** on the PC and the phone | Both on the same tailnet, with HTTPS certificates enabled for the tailnet (Tailscale admin console → DNS → HTTPS Certificates). |
| A **Wear OS 3+ watch** paired to an **Android phone** | Paired through the watch's companion app (for example the Pixel Watch app). |
| **JDK 17** | Needs `javac` and `keytool`. |
| **Android SDK** command-line tools | `platform-tools` (adb), `build-tools;34.0.0` and `platforms;android-34`. |
| `curl`, `unzip`, `zip`, `bash` | Linux or macOS. On Windows, use WSL. |

Install the SDK packages with:

```bash
sdkmanager "platform-tools" "build-tools;34.0.0" "platforms;android-34"
export ANDROID_SDK_ROOT=$HOME/Android/Sdk   # wherever your SDK lives
export JAVA_HOME=/path/to/jdk-17
export PATH=$ANDROID_SDK_ROOT/platform-tools:$JAVA_HOME/bin:$PATH
```

## 3. Server setup: expose OpenMausBot on your tailnet

Run these **on the PC that runs OpenMausBot**. They publish both local ports **to your tailnet only**. Don't use Tailscale Funnel, which would make them public on the internet.
Ports `8446` and `8447` are only examples; any free HTTPS ports work.

```bash
# App server (pairing + chat API used by the helper)
tailscale serve --bg --https=8446 http://127.0.0.1:8799

# Bot API (only needed for "MausBot classic", section 9; the helper also uses it for its reachability check)
tailscale serve --bg --https=8447 --set-path /hooks/api/ http://127.0.0.1:8800/hooks/api/

tailscale serve status    # both should say "(tailnet only)"
```

Your addresses are then `https://<pc-name>.<tailnet>.ts.net:8446` and `https://<pc-name>.<tailnet>.ts.net:8447`.
To check, open the first one from the phone's browser with Tailscale on. It should load something rather than time out.

## 4. Build the two apps

```bash
git clone https://github.com/LazyTechGamer/mausbot-wear.git
cd mausbot-wear

bash scripts/fetch-libs.sh          # downloads Play services Wearable + AndroidX from Google's Maven, checks SHA-256
bash scripts/make-key.sh            # creates YOUR signing key in signing/ (git-ignored). Run once and back it up.
cp config.example.properties config.properties
nano config.properties           # fill in your addresses (see below)
bash scripts/build.sh               # builds out/MausBot-Watch-1.6.apk and out/MausBot-Helper-1.7.apk
```

`config.properties` (git-ignored). The build bakes these values into the APKs:

| Key | Example | Meaning |
|---|---|---|
| `SERVER_URL` | `https://my-pc.tail1234.ts.net:8446` | OpenMausBot **app server** (port 8799 behind Tailscale). The helper pairs and chats here. |
| `BOT_API_URL` | `https://my-pc.tail1234.ts.net:8447` | OpenMausBot **Bot API** base. The helper only forwards to `BOT_API_URL/hooks/api/bots/…`. |
| `START_BOT_ID` | *(empty)* | Bot the watch opens on. Leave it **empty** to open the bot list instead (see screenshot below). |
| `START_BOT_NAME` | `Assistant` | Label shown for the start bot until the bot list loads. |
| `CLASSIC_BOT_ID` | *(empty)* | Only for MausBot classic (section 9). |
| `DEVICE_LABEL` | `Wear OS watch (MausBot Helper)` | Name your computer shows when the helper asks to be allowed. |

Both URLs must be `https://host:port` with no path and no trailing slash. The build script checks this.

<img src="docs/screenshots/watch-12-no-start-bot.png" width="200" alt="Watch opening on the All bots list when START_BOT_ID is empty">

*With `START_BOT_ID` empty, the watch opens on **All bots**. Tap a bot to start.*

> **Keep `signing/` safe and private.** Every future update must be signed with the same key, or Android refuses to install it over the old version.
> You'd have to uninstall first, which deletes the helper's pairing. The `.gitignore` already keeps `signing/`, `config.properties`, `libs/` and `out/` out of git.

To check that both APKs carry the same certificate:

```bash
$ANDROID_SDK_ROOT/build-tools/34.0.0/apksigner verify --print-certs out/MausBot-Watch-1.6.apk  | grep SHA-256
$ANDROID_SDK_ROOT/build-tools/34.0.0/apksigner verify --print-certs out/MausBot-Helper-1.7.apk | grep SHA-256
```

## 5. Install the phone helper

1. Copy `out/MausBot-Helper-1.7.apk` to the phone and open it, or use `adb install -r out/MausBot-Helper-1.7.apk` with USB debugging on.
   Android will ask you to allow installs from that source.
2. Turn **Tailscale on** on the phone.
3. Open **MausBot Helper**.

<img src="docs/screenshots/phone-01-helper.png" width="300" alt="MausBot Helper on a phone, before the watch and Tailscale are connected">

*First launch on an emulator with no watch and no Tailscale, so both checks show ✗. On a real phone, with the watch connected and Tailscale on, you should see
**Watch: ✓ \<watch name\>** and **MausBot: ✓ reachable over Tailscale**. Tap **Check again** after fixing either one.*

## 6. Install the watch app (wireless adb)

The watch and the PC must be on the **same Wi-Fi**.

1. On the watch, open **Settings → System → About → Versions** and tap **Build number** 7 times to unlock Developer options.
2. Open **Settings → Developer options** and turn on **ADB debugging**, then **Wireless debugging**.
3. In **Wireless debugging**, tap **Pair new device**. The watch shows an **IP:port for pairing** and a **6-digit code**:
   ```bash
   adb pair <ip>:<PAIRING-port>      # enter the 6-digit code when asked
   ```
4. Go back to the main **Wireless debugging** screen. It shows a **different** IP:port, the **connection (debug) port**:
   ```bash
   adb connect <ip>:<DEBUG-port>
   adb -s <ip>:<DEBUG-port> install -r out/MausBot-Watch-1.6.apk
   ```

> **Pairing port vs. connection port:** `adb pair` uses the port shown **under "Pair new device"**, and it is only valid while that dialog is open.
> `adb connect` and `install` use the port shown on the **main Wireless debugging screen**. They are always different numbers.
> The debug port can **change** after the watch sleeps or restarts, so read it again before every `adb connect`. You only need to pair once per PC.

5. When you're done, turn **Wireless debugging** off on the watch.

> Some PCs can't reach the watch on a wired LAN interface even though Wi-Fi works.
> `python3 scripts/wifi-forward.py <local-port> <watch-ip> <debug-port> [wifi-iface]` forwards a local port over the Wi-Fi interface (Linux only; check yours with `ip link`). Then run `adb connect 127.0.0.1:<local-port>`.

## 7. Pair the helper with OpenMausBot

Pairing gives the helper a **"Chat and approvals only"** session. That's never full access.

**Option A, approve on the computer (recommended, nothing to type):**

1. On the phone, open MausBot Helper and tap **Ask my computer to allow this**.
   **Keep the helper screen open** until it says *Paired*. Android pauses a backgrounded app, and the request then expires uncollected.
2. On the PC, OpenMausBot asks you to allow **"Wear OS watch (MausBot Helper)"** (your `DEVICE_LABEL`) for chat and approvals only.
   Check that the code it shows matches the one on the phone, then click **Allow**. You have 10 minutes.
3. The helper shows **✓ Paired**. If the server ever offers a wider scope than chat and approvals, the helper signs that session out and refuses it.

**Option B, pairing code (fallback):**

1. In OpenMausBot on the PC, go to **Settings → Devices → Add a device → Computer**, choose **Chat and approvals only**, and create the code.
   Choose *Computer*, not *Phone*. The Phone option shows a QR code for the OpenMausBot app and gives you nothing to type.
2. Type the code into the helper's **Pairing code** box (dashes are optional) and tap **Pair** within the code's lifetime.

You can revoke the helper at any time in **OpenMausBot → Settings → Devices**, or tap **Unpair** in the helper.
Never paste a pairing code into a chat or send it to anyone.

## 8. Using it

| | |
|---|---|
| <img src="docs/screenshots/watch-01-start.png" width="180"> | **Start.** The name at the top is the bot you're talking to. Tap it to pick another. **Chat / Cards** switches views. Bottom row: keyboard, bot badge (also opens the bot list), mic. |
| <img src="docs/screenshots/watch-02-all-bots.png" width="180"> | **All bots.** Every bot your OpenMausBot account can see. *Working* means the bot is busy; *New reply* means unread. Bots that aren't shared with you show an access notice when opened. |
| <img src="docs/screenshots/watch-03-conversations.png" width="180"> | **Conversations.** Scroll to the bottom of a chat and tap **\<bot\> conversations** for its recent threads, or start a **New conversation**. |
| <img src="docs/screenshots/watch-04-chat.png" width="180"> | **Chat view.** Your messages are blue; the bot's replies are grey (tap one to hear it read aloud). |
| <img src="docs/screenshots/watch-05-approval-card.png" width="180"> | **Approval cards** are read-only on the watch. Answer them in the OpenMausBot app. |
| <img src="docs/screenshots/watch-06-cards.png" width="180"> | **Cards view.** The same conversation, one card per reply, showing the question it answered. |
| <img src="docs/screenshots/watch-07-type.png" width="180"> | **Type.** Tap the keyboard button, enter text, then tap **Done**. Use the **mic** button to dictate instead. |
| <img src="docs/screenshots/watch-08-review.png" width="180"> | **Review.** Check the words. **✕** cancels and **↑** sends. Nothing is sent until you tap ↑. |
| <img src="docs/screenshots/watch-09-waiting.png" width="180"> | **Waiting.** The dots show the bot is working. The watch keeps checking for up to 6 minutes. You can switch bots meanwhile, and the reply lands in the right conversation. |
| <img src="docs/screenshots/watch-10-reply.png" width="180"> | **Reply.** Follow-ups stay in the same conversation. *(The screenshot shows the demo bot's canned reply.)* |

## 9. Optional: MausBot classic (single bot with a Bot API key)

Classic mode talks to **one** bot through OpenMausBot's **Bot API**, using a Bot API key stored on the watch.
To open it, scroll to the bottom of a chat and tap **MausBot classic**. You don't need it if the helper is paired.

<img src="docs/screenshots/watch-13-classic-setup.png" width="180" alt="MausBot classic before a key is set">

1. In the OpenMausBot desktop app, open the bot's settings. At the bottom, in **Bot API**, turn on **Let apps talk to this bot**, then click **New key** and copy it.
   Store the key in your password manager.
2. Set `CLASSIC_BOT_ID` in `config.properties` (or pass `BOT=<id>` below), build, and install.
3. Send the key to the watch over adb. It's read from a hidden prompt or a file and never put on a command line:
   ```bash
   bash scripts/setup-watch.sh <watch-ip>:<debug-port>          # or: bash scripts/setup-watch.sh <ip:port> ~/key.txt
   ```
4. Some models can't take restricted Bot API calls. If classic replies come back refused (for example *"MausBot refused: …"*), either turn on **Acts as me** in the same Bot API box,
   or switch that bot to a model that supports it. **Acts as me** runs watch messages as your own work at the bot's access level, so treat the key like a password.
   Making a **New key** switches **Acts as me** off again.

## 10. Troubleshooting

| Symptom | Fix |
|---|---|
| <img src="docs/screenshots/watch-11-helper-not-answering.png" width="140"><br>*"Your phone helper didn't answer"* | The phone is out of Bluetooth range, the helper isn't installed, or the helper is signed with a **different key**. Rebuild both apps with the same `signing/` key. Then check that the helper shows *Watch: ✓*. |
| *"Pair MausBot Helper on your phone to reach all your bots"* | The helper isn't paired yet. See section 7. |
| *"The phone's pairing has expired or was revoked"* | Pair again (section 7). |
| *"Your phone can't reach OpenMausBot. Check that Tailscale is on."* | Tailscale is off on the phone, the PC is asleep, or `tailscale serve` isn't running. Check `tailscale serve status` on the PC and open `SERVER_URL` in the phone's browser. |
| *"\<Bot\> isn't available to you here"* | That bot isn't shared with the paired account. |
| Helper: **Watch: ✗ not found** | Open the watch's companion app on the phone and make sure the watch is connected. |
| Helper says *"It was denied"* or *"The request ended before the phone collected it"* | Tap **Ask my computer to allow this** again and keep the helper screen in front until it shows *Paired*. |
| `adb pair` fails | You used the connection port. Use the port shown under **Pair new device**, while that dialog is open. |
| `adb connect` says *no route to host* or *failed to connect* | The debug port changed. Read it again on the watch. Also check that the watch is on the same Wi-Fi as the PC. |
| `adb install` fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The installed app was signed with another key. Uninstall it first (`adb uninstall org.lazytechgamer.mauswatch`), which loses saved settings, or build with the original key. |
| Build: *Missing …/aapt2* or *android.jar* | Set `ANDROID_SDK_ROOT` and install `build-tools;34.0.0` and `platforms;android-34`. |
| Build: *Checksum mismatch* | A download from Google's Maven was corrupted or changed. Delete `libs/` and run `bash scripts/fetch-libs.sh` again. |
| Watch logs | `adb -s <ip:port> logcat -s MausWatch`. Phone: `adb logcat -s MausHelper`. Keys, tokens and message text are never logged. |

**Demo mode (no phone or account needed, for testing screens on an emulator):**

```bash
adb shell am force-stop org.lazytechgamer.mauswatch
adb shell am start -n org.lazytechgamer.mauswatch/.SetupActivity --es fixture on    # or: offline | off
```

The screens then say *"Demo data, not your account"*. Switching demo mode on or off clears the watch's cached conversations.
`SetupActivity` can only be started from adb, because it is protected by a permission that only the shell and system hold.

## 11. Security notes

- The helper session is **chat and approvals only**. The helper refuses and signs out any wider session.
  It's stored encrypted with a non-exportable Android Keystore key, is excluded from backups, and is never sent to the watch.
- The watch can't approve anything. Approval cards are read-only.
- The helper only forwards to the fixed OpenMausBot routes listed in `phone-helper/src/.../Ops.java`, plus `BOT_API_URL/hooks/api/bots/…`. It follows no redirects and allows no cleartext HTTP.
- Each send has a send ID, so a resend after an unclear result is posted only once.
- Keep everything on your tailnet. Don't expose ports 8799 or 8800 with Funnel or port forwarding.

## 12. Updating and uninstalling

- To update: bump `versionCode`/`versionName` in the app's `AndroidManifest.xml`, run `bash scripts/build.sh`, and install with `adb install -r` (same key).
- To uninstall: `adb -s <ip:port> uninstall org.lazytechgamer.mauswatch` on the watch, and uninstall MausBot Helper on the phone.
- To revoke access: in OpenMausBot, go to **Settings → Devices** and remove the helper's entry. Turn the Bot API off for a bot to revoke its key.
- To stop the tailnet routes: `tailscale serve --https=8446 off` and `tailscale serve --https=8447 off`.

## Repository layout

```
watch-app/        Wear OS app (BotActivity = multi-bot UI, MainActivity = MausBot classic, Fixture = demo data)
phone-helper/     Phone helper (HelperActivity = screen, RelayService = Data Layer relay, Ops = allowed routes, Session = pairing)
scripts/          build.sh, fetch-libs.sh, make-key.sh, setup-watch.sh, wifi-forward.py
docs/screenshots/ Images used in this guide
art/              Mascot artwork (see NOTICE)
```

## Licence

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE). This is an independent community add-on and isn't an official OpenMausBot project.
Google Play services and AndroidX libraries are downloaded at build time from Google's Maven repository under their own licences, and they aren't included in this repository.
