# Ludo 3D for Android

Play with two to four colours. Install the same APK on each phone. One phone runs the Wi-Fi room, so a computer, account and internet connection are unnecessary during a game. **Play offline** also works with a single phone.

## Start a Wi-Fi game

1. Connect the phones to the same trusted Wi-Fi network. The network must let devices contact each other over private IPv4. Some guest networks isolate devices.
2. On one phone, tap **Host game**, set a name and avatar, then choose a colour. Open **Invite** to show the room code, address and QR code.
3. Everyone else taps **Join Wi-Fi**, chooses the matching room and takes a seat. If the room is missing, use **Join by address** with the host’s IP and port. A scanner that opens `ludo3d://` links can also open the QR invite.
4. The host taps **Start game**. Leave Ludo running on the host. The game requests a foreground service while hosting, but Android can still interrupt a room.

Each phone can take more colours with **+ Friend here**. The host can add a **+ Bot** to an empty colour. Tap a player in the lobby to edit your own profile or manage seats. **Play offline** starts with a bot opposite you. Tap the bot to remove it for pass-and-play.

The Android room uses local WebSockets. Traffic is unencrypted. Play on a trusted network with people you know. The browser edition has its own Node and Socket.IO server and cannot join an Android room.

## If the host disappears

1. Play pauses on the remaining phones. Compare the room code and **Save #** on the connection screen. If the app closed, open **Saved games** and select the room.
2. Pick **one** phone with the newest copy. Tap **Resume as host** and confirm. An in-progress match opens paused, including the current player and any unused roll.
3. On the other phones, including the original host, choose **Find a room** or **Saved games → Join the new host**. Choose the same room. Use the new host’s address if needed. Each phone automatically reclaims its own colours.
4. Once everyone is back, the host taps **Continue game**. **Continue with bots** lets the group play while someone is missing. That player can reclaim control by rejoining.

If only a guest drops out, the host pauses the match and the guest can **Retry previous host**. If the room still exists, rejoin it before starting a second host.

If two phones continued separately, the app blocks conflicting saves even when their numbers match. Agree on which board to continue. **Keep both & join** on the returning phone stores its existing board as a separate room with a new code before adopting the host’s version. The two histories cannot be merged.

## What gets saved

- The host saves each change, including dice rolls, moves, rankings and lobby seats. Each connected phone with a seat stores a full copy before acknowledging it. The host waits for these acknowledgements before advancing play.
- A write failure or a missing seated phone pauses an active game. If a phone vanishes during a write or transfer, its last unconfirmed change may exist on only some phones. Check the save numbers before resuming.
- Each room has two alternating files with checksums in the app’s private storage. A damaged latest file falls back to the previous readable one. Saved games and the device key used to reclaim seats stay on the phone. Uninstalling Ludo or clearing app data removes them. There is no cloud backup.
- **Save & exit** keeps the room for later. **End match** resets the board to the lobby after confirmation. After results, **Play again** returns everyone to the lobby.

## Controls and rules

Flick the die or tap **Roll dice**. Tap a glowing piece, drag it to its destination, or use **Move**. Drag the garden to rotate and pinch to zoom. The lower buttons reset the camera and switch to an overhead view. Use the top buttons for lighting, sound and the game menu. Tap a character to make it react.

On Android the garden stays still. The trees, flowers and lanterns share a few 3D meshes, and day and night mode still work. While waiting, the game aims for about 20 frames per second. Touching the board, rolling, moving or adjusting the camera restores the active frame rate. The browser edition keeps its animated garden.

Roll a six to leave the yard. Stars and starting squares are safe. A capture, six or arrival home earns another roll. Three sixes in a row end your turn. Finish each piece with an exact roll. The first player with all four home wins. Remaining players play for the other places.

Equivalent moves are selected automatically after four seconds. On Wi-Fi, autoplay takes over after 30 seconds of inactivity. Use **I’m back** in the menu to resume control. If all humans are away, play pauses.

## Android project

The Java and XML app handles rooms, rules, persistence and controls. The 3D garden uses the existing Three.js renderer locally in Android System WebView. It needs Android 8 or later, WebGL and a WebView with import map support. Building this project needs neither Node nor the NDK.

## Build on this phone

From the repository root, run

```sh
cd ludo/android
./gradlew install
```

The Termux install task builds the debug APK and calls `termux-open` to request installation. Android controls the confirmation step. If the terminal app does not open the installer, tap [app-debug.apk](app/build/outputs/apk/debug/app-debug.apk) in the workspace.

To build without opening the installer and run the rules, save, networking and lint checks, run the following in `ludo/android`.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

The networking tests run separate rooms on loopback with independent save directories. To check physical Wi-Fi discovery and handoff, start a game on two phones, close the host after a confirmed roll, then follow the recovery steps above. Confirm the same roll and colours return before continuing.

## Build setup

The wrapper downloads Gradle 8.13. The Android Gradle plugin downloads the missing Android 36 platform and Build Tools 35.0.0 after the standard SDK license has been accepted in that SDK. On a new Termux setup install `pkg install openjdk-17 aapt2 android-tools` and use a licensed Android SDK at `$HOME/Android/Sdk` or set `ANDROID_HOME`. For a desktop build, open this directory in Android Studio with JDK 17.

On Android, `gradlew` selects `$PREFIX/bin/aapt2`. The `prepareBoard` task copies only the shared renderer modules from `../public/js` and fetches the Three.js archive pinned by `../package-lock.json`. It checks the archive against the lockfile before bundling it. Keep this project inside `ludo/`. After the first build, `./gradlew assembleDebug --offline` reuses the cache.
