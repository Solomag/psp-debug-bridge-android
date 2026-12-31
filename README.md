# pspdb for Android

[Русский](README.ru.md)

Control a PSP from an Android phone. The app talks to the [PSP Debug Bridge](https://github.com/Solomag/psp-debug-bridge) plugin (pspdb), the same one the PC tool uses. Nothing else has to be installed on the PSP.

- **Screen**: the PSP's picture live, with on-screen buttons and a stick; full screen sideways. When the connection breaks, the PSP lets the buttons go.
- **Files**: look through the Memory Stick, download, upload, make folders, delete (always asks first).
- **Status**: battery, free space, what runs now, versions; screenshot, the plugin's log, the last crash; start a game, restart, turn off.
- **Tools** (plugin 2.10):
  - *Saves*: copies of saved games on the phone, with history; compare with the PSP and put a copy back (the save as it was is copied first). Export everything as a ZIP.
  - *Plugins*: ARK's `PLUGINS.TXT`: switch, install a `.prx`, remove, undo. If the PSP does not reach the menu after a change, pspdb puts the old list back (not when pspdb is off for the menu or the new plugin starts before it; the app says so).
  - *Memory scan*: find a value in the running game, change or freeze it, add it to the CWCheat / TempAR database.
  - *Button recording*: record what is pressed on the PSP and play it again.

## What you need

- Android 10 or newer.
- A PSP with the pspdb plugin **2.4 or newer**; the tools need **2.10**.
- For Wi-Fi: the phone and the PSP in the same network. For USB: a phone with USB host (OTG) and an OTG adapter.

The app asks for two permissions, both about the network. It connects only to the PSP.

## Connecting

**Wi-Fi.** Type the PSP's address or press “Find in my network”. The address is in the first line of `pspdb ping` on a PC, or in the router's list of devices.

**USB.** Plug the PSP into the phone through an OTG adapter and press “Connect over USB cable”. Tried with a PSP-3000 and a Pixel 6 Pro: about 27 pictures a second, files at 5–7 MB/s. Before 0.2.1, files over 4 KB could not be sent to the PSP over USB.

If it does not connect:

| What the app says | What it usually is |
|---|---|
| The PSP does not answer | The PSP is off or asleep, its WLAN switch is off, or the address is wrong. If a PC reaches the PSP and the phone does not, the router keeps its Wi-Fi clients apart. Look for “client isolation” or “AP isolation” in its settings; guest networks usually have it on. Some routers lose the link only for a while: try again in a few minutes. |
| Accepted the connection and is silent | The plugin serves one client at a time. Close `pspdb view` on the PC or the app on another phone. |
| The plugin does not answer | Another device has this address, or the plugin is not running. |

## Good to know

- Over Wi-Fi expect about 8–11 pictures a second. “Sharper” sends the full 480×272 picture at about 3 a second, in a game sometimes fewer.
- Files go over Wi-Fi at about 0.5 MB/s (plugin 2.16 and newer; older plugins were about a fifth of that). Over USB they are much faster — see the USB line above.
- During a game the “Memory Stick” line may show 2 GB at most: the firmware tells games no more than that.
- Starting a game or restarting closes what runs on the PSP. The app asks first. The PSP answers again in up to a minute. Some games leave no memory for Wi-Fi, and then it does not answer until you leave the game.
- “Start” works for ISO/CSO files and homebrew, not for PS1 and PlayStation Store games. That is the plugin's limit.
- In the background the app gives the connection up, because the PSP serves one client. A file transfer, a memory scan or a copy of saves that is already running goes on: the app shows a notification while it works (on Android 13 and newer, if you allowed notifications at the first connection; the work goes on either way). Android may still stop it after several hours.
- When “Upload” replaces a file, the new one goes up under another name first and takes the old one's place only once it is whole on the PSP (plugin 2.12.2 and newer), so a broken transfer leaves the old file untouched. With an older plugin the target is emptied at once, and then a broken transfer loses it; the app says which happened.
- Put a save back, or change plugins, with the PSP in its menu and leave it on until the app says it is done. If a restore is cut off, “Saves” offers to repair it; the save from before stays on the phone.
- Copies of saves and earlier plugin lists live in the app's own storage and **go away when the app is uninstalled**. To keep the saves, press “Folder for copies” in “Saves” and choose a folder of the phone: every copy is then also written there, and copies found there come back after a reinstall. “Export ZIP” still makes an archive that unpacks into the `saves` folder of the PC tool.
- With plugin 2.15 the copies of each PSP are kept apart, in a folder named by the ID the plugin gives that PSP. The copies made before go to the first such PSP that connects.
- A PSP Go that runs the plugin from its own storage (`ef0:`): saves, plugins, the log and the file list work there. This is written and covered by tests, **not tried on a PSP Go**.
- A memory scan sends the game's whole memory to the phone: about 20–50 MB, a couple of minutes over Wi-Fi, seconds over USB. If the link breaks on the way, the scan waits for the PSP and goes on from the same place, as long as the same game is running.
- The profiler of the PC tool is not in the app: it needs the program's symbol file.

## Building

JDK 17 and the Android SDK (platform 35). No libraries besides Android itself.

```
./gradlew testDebugUnitTest     # the protocol against a fake PSP
./gradlew assembleRelease       # app/build/outputs/apk/release
```

The release build is signed when there is a `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`) next to `settings.gradle`; otherwise it comes out unsigned.

`proto/` is the protocol in plain Java, without Android; the rest is the app. To try the screens without a PSP, run `FakePspMain` from the tests and `adb reverse tcp:5560 tcp:5560`, then connect to `127.0.0.1`.

## License

GPL-3.0. See [LICENSE](LICENSE).
