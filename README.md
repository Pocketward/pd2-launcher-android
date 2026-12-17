# PD2 Launcher for Android

> **Unofficial.** PD2 Launcher is a community-made tool. It is not affiliated with or endorsed by the Project Diablo 2 team or Blizzard Entertainment.

Play [Project Diablo 2](https://www.projectdiablo2.com/) on your Android phone or handheld. The app runs the official PD2 launcher, keeps the game up to date, lets you manage your loot filters, and lets you play online.

## Features

- **Install with no PC:** use Blizzard's official installers, or **Fast download**, our own high-concurrency installer, which downloads Diablo II and Lord of Destruction from Blizzard's CDN in minutes. The app then installs Project Diablo 2. Or import your existing PC installation (**Use files you have**).
- **Online and single player.**
- **The official PD2 launcher:** for loot filters and its other settings.
- **Game updates:** **Play** finds a new PD2 version and asks you first.
- **Loot filters:** pick one of PD2's loot filters in **Settings → Game → Loot filters**. It updates at each **Play**.
- **Mods:** set the **Game program** and **Launcher program** and their start options in **Settings → Game**. We do not officially support mods: many optimizations are made specifically for Project Diablo 2 (see the [FAQ](docs/FAQ.md#do-you-support-mods)).
- **Controllers:** Bluetooth and USB, with a button layout for each controller and a mouse mode.
- **Touch:** a trackpad pointer or direct touch, and on-screen controls that you can arrange.
- **Mouse and keyboard:** USB or Bluetooth, as on a PC.
- **In-game menu:** settings while you play. The game does not pause.
- **Frame rate and display:** frame rate, game resolution, fit to screen or center.
- **Low sound delay.**
- **Your files:** in Android's Files app. **Save sync** keeps your characters in a folder for a sync app, such as Syncthing.
- **Release channels:** choose **Stable** or **Beta** in **Settings → App**. The app updates itself in place and keeps your game, characters and settings. Unless the notes of a release say otherwise, you can switch back and forth between Stable and Beta.
- **Settings:** six pages (Display, Game, Controls, Files and saves, App and Help). On a handheld, the list and the page show side by side. With a controller, **L1** and **R1** go from page to page.
- **Graphics driver:** pick the **App driver**, the **Phone driver** or the **Software driver** in **Settings → Display → GPU**.
- **Server status:** **Play** shows the status of the Project Diablo 2 server and the number of players in game.
- **On your device:** no root and no PC streaming. The game uses your device's own graphics chip.

## See it run

https://github.com/user-attachments/assets/f294dbf7-d77c-46bf-a42d-584854420aa3

<p align="center">
  <img src="docs/media/install-blizzard.gif" width="49%" alt="The install from Blizzard's installers, from the device check to the game">
  <img src="docs/media/import-pc.gif" width="49%" alt="The import of a game folder that was copied from a PC">
</p>
<p align="center"><b>Left:</b> install from Blizzard's installers on the device, with no PC (sped up). <b>Right:</b> import a game folder that you copied from your PC.</p>

<p align="center">
  <img src="docs/media/walk.gif" width="49%" alt="Walking in town with the on-screen controls">
  <img src="docs/media/edit-controls.gif" width="49%" alt="Over the PD2 main menu: the in-game menu, the Controls screen with the buttons of each mode, then the on-screen layout editor, where the face buttons move and become smaller">
</p>
<p align="center"><b>Left:</b> walk with the on-screen controls, a virtual controller. <b>Right:</b> the in-game menu's <b>Controls</b> screen shows what each controller button does. <b>Edit on-screen layout</b> moves, resizes and fades each on-screen control, and adds buttons for keys.</p>

<p align="center">
  <img src="docs/media/v0.3.8-play-stats.png" width="49%" alt="Play with the server status and the number of players in game">
  <img src="docs/media/v0.3.8-settings-display.png" width="49%" alt="Settings, the Display page">
</p>
<p align="center"><b>Left:</b> <b>Play</b> with the server status and the number of players in game. <b>Right:</b> <b>Settings</b>: the page list and the <b>Display</b> page side by side.</p>

<p align="center">
  <img src="docs/media/v0.3.8-settings-gpu.png" width="49%" alt="Settings, Display, GPU: the App driver, the Phone driver and the Software driver">
  <img src="docs/media/v0.3.8-settings-app.png" width="49%" alt="Settings, the App page with the Stable and Beta channels">
</p>
<p align="center"><b>Left:</b> <b>Display → GPU</b>: the graphics driver (grey in 0.3.8; the 0.4.0 beta turns it on). <b>Right:</b> <b>Settings → App</b>: the <b>Stable</b> and <b>Beta</b> channels and <b>Check now</b>.</p>

<p align="center">
  <img src="docs/media/logs.gif" width="49%" alt="Saving the logs from the Settings">
</p>
<p align="center">For a problem report, <b>Save logs</b> saves the app's logs as one file in a folder that you pick.</p>

## What your device needs

- An ARM64 device with Android 11 or later, using 4 KB memory pages (almost every phone and handheld does).
- A supported GPU:
  - Qualcomm Adreno 6xx, 7xx or 8xx (Snapdragon devices),
  - Arm Mali of the v10 to v13 architectures on Arm's CSF kernel driver, such as the Mali-G310, G610, G710, G615, G715, G720 and G725, or
  - **beta:** Samsung Xclipse (Exynos phones), an older Arm Mali on Arm's job-manager kernel driver (Bifrost and Valhall, such as the Mali-G52, G57, G68, G76, G77 and G78), or the Imagination PowerVR GPU of the Google Pixel 10 and Pixel 11.
- Free storage for the app and its runtime (about 0.6 GB), the game (about 2.7 GB), and the installer downloads (about 2.7 GB). The downloads are needed only during the installation: once the game works, the app offers to remove them.

The app checks all of this when it first starts and says what is missing. A GPU of a supported family that the App driver does not know gets a warning instead: the game may still run. The check does not look at the kernel version.

If the app says that your device is not supported, [open an issue](https://github.com/Pocketward/pd2-launcher-android/issues/new?template=bug_report.yml). Give your device's name and its Android version. If the app shows a GPU name, add it under **What is the problem?**.

## Supported graphics chips

### App driver

The app has its own graphics driver, the **App driver**, for Adreno and Mali GPUs. It knows the GPUs below. For a different GPU of these families, the Check screen shows a warning, and the game may still run.

| Family | GPUs |
|---|---|
| Adreno 6xx | 605, 608, 610, 612, 613, 615, 616, 618, 619, 620, 621, 623, 630, 640, 642L, 643, 644, 650, 660, 663, 680, 690 |
| Adreno 7xx | 702, 704, 710, 720, 722, 725, 730, 735, 740, 750, 753, A32 |
| Adreno 8xx | 810, 829, 830, 831 (**experimental**, awaiting gameplay confirmation on Snapdragon Reality Elite), 840 |
| Mali (v10 to v13) | G310, G610, G710, G615, G715, G720, G725, Immortalis-G715, Immortalis-G720, Immortalis-G925 |

The Check screen shows some of these GPUs with a different name: the Adreno 642L and 643 as Adreno 635, and an Immortalis GPU as the Mali GPU of the same type (the Immortalis-G925 as Mali-G725).

### Samsung Xclipse, older Mali, and Google Pixel 10 and 11

The app also has the App driver for Samsung Xclipse GPUs and for the older Mali GPUs on Arm's job-manager kernel driver: the Mali-G31, G51, G52, G57, G68, G71, G72, G76, G77 and G78 (the newer Mali GPUs keep the App driver above, and another older Mali GPU gets only the Phone driver). On the Pixel 10 and Pixel 11 (PowerVR GPU) the app uses the **Phone driver**: the launcher has no driver for that chip. When the App driver fails in a game, **Play** tells you, and you can pick the **Phone driver** (the phone's own driver) in **Settings → Display → GPU**. The game can be slower with it. The Check screen asks you first (**Try anyway**).

| Tested phone | GPU | Town, first driver |
|---|---|---|
| Galaxy S24 (Exynos) | Xclipse 940 | 60 fps |
| Galaxy S23 FE (Exynos) | Xclipse 920 | 60 fps |
| Galaxy A55 | Xclipse 530 | 58–59 fps (Phone driver: 45–47 fps) |
| Pixel 10 | PowerVR | 55–57 fps |
| Pixel 11 | PowerVR | 60 fps |

Other GPUs that only the Phone driver can run also get **Try anyway**: the game may not work at all.

**Settings → Display → GPU**: pick the **App driver**, the **Phone driver** (your phone's own driver; where two ways can run, you also pick VirGL or Venus) or the **Software driver** (no GPU: the processor draws the game, which can be really slow). At the first start, the app picks the driver for your graphics chip: the App driver where the chip has one, else the Phone driver, else the Software driver. After that, the driver changes only when you pick another one. If a driver has an error, **Play** tells you which driver it was, with a button to this page. On the first game with a new driver, the app asks **Does the game work?**: **Quit** stops the game and opens this page. Where the Phone driver cannot run on your graphics chip, its row is grey. Where one of its two ways cannot run the game on your graphics chip, that way is grey or not there. The renderer follows the driver: Glide, or DirectDraw with the Software driver. Play shows the driver in its top-right corner. When you report a problem, say which driver you used.

## Install

Download the APK from the [releases page](https://github.com/Pocketward/pd2-launcher-android/releases) and open it on your device. Android asks once to allow installs from the app you opened it with (your browser or file manager). The app is not on Google Play. Later versions come through the app itself: see [How do updates work?](docs/FAQ.md#how-do-updates-work).

You need your Diablo II and Lord of Destruction CD keys (two different keys of 26 letters and numbers) and an internet connection; the app downloads Diablo II and Lord of Destruction from Blizzard and Project Diablo 2's files from their official sources. If you already have Diablo II and Lord of Destruction installed on a PC, of any version, you can copy that folder to the device instead and need no CD keys: the app uses it as it is when the Diablo II and Lord of Destruction files are in it.

## Using it

The app walks you through four steps:

1. **Check:** your device, notifications and battery settings (both optional, but without them Android may stop the game while the app is in the background), and the game's support files, which the app unpacks once.
2. **Download:** pick **Fast download** (the default: Diablo II and Lord of Destruction straight from Blizzard, about 2 GB), **Blizzard's installers** (Blizzard's own installers run in the app; this takes longer) or **Use files you have** (your Diablo II folder copied from a PC; the app makes its own copy). For a download, the app gets the installers ready (Blizzard's two small downloaders and Project Diablo 2's files) and asks for your CD keys at once.
3. **Install:** enter your CD keys and accept Blizzard's terms, also while the installers get ready. The app checks the keys first: a red line under a key says what is wrong with it. When you tap **Agree and install**, the game download starts as soon as the installers are ready. With **Fast download**, our own installer downloads both games directly from Blizzard's CDN, with up to 64 connections at the same time, and installs them, much faster than Blizzard's installers: a few minutes on our test phones. With **Blizzard's installers**, the app runs Blizzard's installers unattended, with a small live view of their windows; expect half an hour or more. Then the app installs Project Diablo 2. **Stop** pauses safely and **Resume** continues where it stopped. The app never saves your CD keys: it uses them only for the install. The installed game keeps them, as Diablo II requires; **Repair → Start over** removes the installed game and with it the keys.
4. **Play:** first checks for a new version of Project Diablo 2, then starts the game. When there is a new version, Play asks you: **Update** installs it, then the game starts; **Cancel** keeps your version, and Play then offers **Update** and **Play without updating**. When there is no network or the check fails, the game starts without the check. **Official PD2 launcher** opens Project Diablo 2's own launcher, for example to manage loot filters. When you start the game from it, the launcher closes and the game continues to run. When the official launcher has updated the game files, Play asks you to check them once with **Check files**. Above the buttons at the bottom, Play shows the status of the Project Diablo 2 server and the number of players in game. These numbers come from the public Project Diablo 2 website (api.projectdiablo2.com), with no login.

**Use files you have** always keeps the Project Diablo 2 in your folder as it is, of any version or with a mod: the import does not update it. Before the copy, the app checks the important files: Game.exe, Diablo II.exe, d2data.mpq, d2char.mpq, d2sfx.mpq and d2exp.mpq, and in the ProjectD2 folder Game.exe, ProjectDiablo.dll and PD2Launcher.exe. If a file is missing, the app lists it and the import does not start. If you choose **Use files you have** after a download started, the app removes the downloaded files when it accepts your folder. The app checks for a new version of Project Diablo 2 only when you press **Play**, and you then choose **Update** or **Cancel**.

For PD2 mods and older versions of Project Diablo 2: import your version, turn **Check for game updates** off in **Settings → Game**, and play. The setting is on by default. When it is off:

- Play starts the game as it is installed. The app does not check for new versions of Project Diablo 2 and does not offer **Update**.
- Play asks for **Check files** only when Game.exe changes or a game file is missing. **Check files** then keeps the files that you have. It cannot bring back a missing file: for that, turn the setting on.
- The official PD2 launcher can still update the game when you open it. The app keeps the files that it leaves.

To get the newest version again, turn the setting on: when there is a newer version, Play then offers **Update**. This setting does not change the updates of the app itself.

In the game:

- **Touch:** with **Trackpad** (the default), your finger moves the pointer as on a laptop's trackpad. Tap to click where the pointer is. To hold the left button, tap, then touch again at once and move. A two-finger tap is a right click. **Pointer speed** sets how far the pointer moves. With **Direct**, the pointer goes where you touch: tap to click, long press for a right click, and drag to hold the left button. Choose at **Touch** in the in-game **Controls** screen or in **Settings → Controls**. On-screen controls (a virtual controller) show while no controller is connected; switch them with **On-screen controls** in the in-game menu and arrange them with **Edit on-screen layout** in its Controls screen.
- **Controller, mouse and keyboard:** see [How do I use a controller?](docs/FAQ.md#how-do-i-use-a-controller) and [Can I use a mouse and a keyboard?](docs/FAQ.md#can-i-use-a-mouse-and-a-keyboard) in the FAQ.
- **In-game menu:** the floating button, Android's Back gesture, or the controller chord opens a menu on the right edge, without pausing the game. **L1** and **R1** step through **Quick**, **Controls** and **Settings**. While the menu is open, the game runs at its background frame rate, and the on-screen controls show dimmed and do not work (with **Slower game in the background** on). **Quick:** On-screen controls, Keyboard, Copy Item (copies the item under the pointer to Android's clipboard), Paste Text (pastes Android's clipboard into the open chat line), Frame rate and FPS counter. **Settings:** Slower game in the background, Sound in background, Keep the screen on during play, and Stop game. The gamepad icon opens **Controls**, which keeps the menu's side bar: pad mode and mouse mode (**Use mouse mode** or **Use pad mode** switches the controller, as Select + Start does), what each button does (press a button's row to change it), the pointer speed and the on-screen layout.
- **Settings:** six pages. **Display:** the GPU (App driver, Phone driver or Software driver), the renderer (set by the GPU driver: Glide, or DirectDraw with the Software driver), the game resolution (the game's own 1068 × 600 by default, or a custom size; on a smaller screen, its full size), the picture size (Fit to screen: the game's menus and the game as large as the screen allows; or Center: each game pixel as one screen pixel), the graphics profile (Default or Performance), the frame rate, Slower game in the background, the FPS counter and Keep the screen on during play. **Game:** Check for game updates, then the options that **Play** gives Diablo II: Skip to Battle.net and Sound in background. **Controls:** the on-screen controls, the buttons (the same Controls screen as in the game), Touch, the pointer speed, and the menu and mouse-mode chord. **Files and saves:** the game folder, Save sync and storage. **App:** your version, Check now, the update channel (**Stable**, and **Beta** when a test version is out) and About. **Help:** Detailed logging, Save logs, and Android's notification and battery settings. Each page shows its current values in the list. On a handheld the list and the open page show side by side; on a phone the list comes first. With a controller, **L1** and **R1** step through the pages.

The game keeps running when you switch apps; a notification shows while it does. The official PD2 launcher, a download and an install also keep running, with the same notification. Its **Close** button stops them safely (an install pauses, and **Resume** continues it later) and closes the app. When nothing runs, there is no notification: the app stops in the background 10 seconds after you leave it, and at once when you close it or swipe it away.

## Your files

Your characters are kept apart from the installation, so an update or a new install of Project Diablo 2 never touches them. The game folder, with your characters and loot filter, shows in Android's Files app under **PD2 Launcher**: **Open in Files** in **Settings → Files and saves** opens it. You can put files of all types in the game folder, for example the .dll files of a mod. These files run with the game: put only files that you trust there, and give the game folder to another app only if you trust that app.

For backups, **Save sync** and uninstalls, see [Where are the game folder and my characters?](docs/FAQ.md#where-are-the-game-folder-and-my-characters) and [How do I sync my characters with Syncthing?](docs/FAQ.md#how-do-i-sync-my-characters-with-syncthing) in the FAQ.

## Problems

The [FAQ](docs/FAQ.md) answers the common problems. For a different problem, open an [issue](https://github.com/Pocketward/pd2-launcher-android/issues) and attach the app's logs: see [How do I send logs?](docs/FAQ.md#how-do-i-send-logs).

## How it works

The app shares its installation engine with PD2 Launcher for Linux and runs the game on your device's GPU. It needs no Linux container app. [PD2 Launcher for Linux](https://github.com/Pocketward/pd2-launcher-linux)

The game runs in Wine 11.0 built for ARM64. Wine runs natively on your device's CPU; Box64's WowBox64 translates only the 32-bit x86 code of the game, the installers and Project Diablo 2's own launcher.

## Building from source

This repository holds the Android app (`android/app/`), the shared view (`shared/launcher-ui/`), its engine (the PD2 Launcher's Rust crate at the repository root), the Linux programs and patches it carries (`android/userland/`) and the game's runtime (`android/runtime/`: Wine, Box64's WowBox64, the two prefix templates and .NET). The build runs in pinned containers (Podman or Docker); the prefix templates and the engine's identity check also need qemu-user for ARM64 on the host. The build compiles the engine without its window, and fetches Wine, Box64, glibc, Mesa, the X server, the Debian packages, .NET and the Visual C++ redist at pinned versions, with the patches in `android/userland/` and `android/runtime/` applied on top. See [`docs/BUILDING.md`](docs/BUILDING.md) for the steps and [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for how the pieces fit together.

## Disclaimer

Project Diablo 2, Diablo, and Blizzard are names of their respective owners. PD2 Launcher contains none of their software or data: it downloads Blizzard's installers and Project Diablo 2's files from their official sources on your device.
