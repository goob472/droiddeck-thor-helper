# Goob's ThorFixer

An all-purpose fixer app for the **AYN Thor** (Snapdragon 8 Gen 2, Adreno 740). It was previously called
DroidDeck Thor Helper, and the package name and this repository are unchanged, so existing installs and
Obtainium keep updating.

* **Thor fixes** (root): the [RAM fix](#ram-fix-root-loading-screen-kills-on-the-ayn-thor) for loading-screen kills,
  and the [DroidBridge Launcher file access fix](#droidbridge-launcher-file-access-fix-root).
* **DroidDeck games** (no root): tuned [DroidDeck](https://github.com/Droid-Deck/DroidDeck) settings, one game at a time,
  applied through DroidDeck's folder via Android's file picker.

## Access: DroidDeck's folder, through Android's file picker (no root)

DroidDeck exposes its app folder to Android's file picker through its own documents provider. The first
time you open this app, it asks you to pick that folder: in the picker, open the ☰ menu, tap
**DroidDeck**, then **Use this folder** and **Allow**. Android remembers the grant.

* Android only gives this app the folder you picked. Every operation is also checked against that
  folder in [`Scope.kt`](app/src/main/java/com/goob/ddhelper/Scope.kt).
* Files are created and written by DroidDeck's own provider, so their owner and permissions are always
  what DroidDeck expects.
* If DroidDeck has a Steam library on shared storage or an SD card, the app asks for that library folder
  separately (**Grant library folder**).
* No root is used. The app can't close DroidDeck itself, so before applying it asks you to close it,
  with a **Force stop DroidDeck** shortcut to Android's App info page. If Steam is running when you apply,
  it can rewrite its config on exit and undo the change.

Each game's details show an install check: every Steam library looked at and why the game was or
wasn't found there (missing appmanifest, missing install folder, or missing executable).

## What it changes

It writes the same files DroidDeck's own settings screens write, for the selected game's Steam app ID only:

| What | File (under DroidDeck's `files` folder) |
| --- | --- |
| FEX preset and environment fixes | `game-environment.json` → `games["<appid>"]` (DroidDeck → Games → Game environment) |
| Steam launch options | `linuxfs/root/.local/share/Steam/userdata/<id>/config/localconfig.vdf` |
| Game tweaks (intro movies, `Engine.ini`, `graphics_option.ini`, registry) | the game's install folder and its Proton prefix |

It backs up every file to its own data folder and records each previous value, so **Revert** restores
exactly what you had. DroidDeck picks the changes up the next time you launch the game.

A game's buttons are greyed out until its install is found inside DroidDeck: Steam's
`appmanifest_<appid>.acf`, the folder under `steamapps/common`, and the game's executable in it.
Revert stays available if a game is uninstalled after applying.

## Layout

The app follows Material 3 and is laid out like Android's Settings: grouped rows (**Thor fixes**, then
**DroidDeck games**) with a status line and a switch or chevron. In landscape on the Thor's main screen, the selected
row's details and buttons sit in a pane on the right. On a narrow screen (portrait, or the bottom screen) they open
in a bottom sheet. Everything is reachable with the D-pad, and the focused row has a clear outline. Until DroidDeck's
folder is granted, a banner at the top asks for it. The top bar has **Open DroidDeck**, **Choose DroidDeck
folder** and **Log**. The icon is an adaptive icon, including a monochrome version for Android 13 themed icons.

## The game list

Each game row shows its cover art (Steam's 600x900 library capsule from its public CDN, cached on the
device, with DroidDeck's local Steam cache as the offline fallback), its install state and what is applied.
Its details have one button per pack. The button's color, icon and words show its state: **green** is applied,
**red** is not applied, **amber** is only partly applied or has an update. Tapping it applies or reverts:

* **Best settings**: the compatibility and performance profile below.
* **UI mod**: makes the game's UI larger and easier to read on the Thor's
  6-inch screen. It is applied and reverted separately from the settings.
* **Controller fix** (Dead Rising games): installs a community fix mod
  from its author's official GitHub release, after checking its SHA-256.
* **Loading fix** (Disgaea 4 and 5) and **Flicker fix** (Disgaea 5): only for games that show the problem.
* **Audio fix** (de Blob 2): stops a sound that loops forever.

The details also list every change, the notes, the install check and what DroidDeck currently has for the game.

| Game | UI mod |
| --- | --- |
| Maneater | `ApplicationScale=1.25` under `[/Script/Engine.UserInterfaceSettings]` in `Engine.ini` (Unreal Engine's own UI scale) |
| HITMAN WoA | `SteamDeck=1` for the game only. This turns on HITMAN's built-in small-display mode: interaction prompts at twice the default size, larger HUD and menu text, prompts and objectives scaled ×1.2–1.5 |
| Monster Hunter: World | Not possible from outside the game. Its text and HUD sizes are stored in the encrypted save, so the button explains the in-game options instead |
| Dead Rising 2 / Off the Record | No UI scale exists in these games, so the button explains what helps in-game |

## Games

Games and their profiles live in [`app/src/main/assets/games.json`](app/src/main/assets/games.json).
To add a game, add an entry to that file. No code changes are needed.

### Maneater (629820)

Unreal Engine 4.25, Direct3D 11, **Denuvo**. It hangs on the spinning-shark loading screen. The v2 profile
(after v1 still hung) targets that hang three ways:

* **Audio:** PulseAudio with 100 ms latency (`WINE_AUDIO_DRIVER=pulse`, `PULSE_LATENCY_MSEC=100`) instead of
  DroidDeck's DirectAudio. A ProtonDB report of this exact hang was fixed with `PULSE_LATENCY_MSEC=100`.
* **Threads:** all of FEX's memory-ordering emulation (TSO) on, plus full x87 precision.
* **Loading:** Unreal's async loading thread off (`s.AsyncLoadingThreadEnabled=False` in `Engine.ini`).
* Kept from v1: `FEX_SMCCHECKS=full` and `FEX_HIDEHYPERVISORBIT=1` for Denuvo, `OPENSSL_ia32cap=:~0x20000000`,
  skipped intro MP4s, handheld `Engine.ini` tweaks, and `-USEALLAVAILABLECORES`.

When a newer profile is bundled than the one applied, the game's button turns amber and reads **update available**; tapping it
reverts the old profile and applies the new one.

### Monster Hunter: World (582010)

MT Framework, no Denuvo (removed in 2021). Very CPU-heavy.

* FEX: DroidDeck's Performance + TSO preset (main TSO keeps MT Framework's threads from deadlocking).
* `graphics_option.ini`: `DirectX12Enable=Off` (DXVK is faster than DX12 on Proton), 1280x720,
  30 fps cap, and the heavy effects off. The game creates this file on first launch, so launch once
  before applying.

### HITMAN World of Assassination (1659040)

Glacier 2, Direct3D 12 only (VKD3D-Proton), no Denuvo.

* Launch options `%command% -skip_launcher`.
* `VKD3D_CONFIG=nodxr` with `VKD3D_FEATURE_LEVEL=12_1` hides ray tracing, the main cause of freezes and
  a startup crash under Proton (DroidDeck #1293). `VKD3D_FRAME_RATE=30`
  caps the frame rate; in-game V-Sync and system fps limits should stay off (camera judder on Steam Deck).
* Against stutter: `TextureResolution` and `ShadowQuality` lowered in the registry, a 4 GB Mesa shader cache, and
  in-game advice for settings with no known registry name. The details list the game's registry values.
* FEX: Performance + TSO.
* Render scale is set to 75% through the `SuperSampling` registry value in the prefix's `user.reg`.
  Only values the game already wrote are changed, keeping their type.

### Dead Rising 2 (45740) and Dead Rising 2: Off the Record (45770)

Forge engine, 32-bit Direct3D 9 through DXVK.

* FEX: Performance + TSO.
* Audio crackling: DirectAudio gets a bigger buffer for these games only (`AUDIO_DIRECT_MS=100`,
  `AUDIO_DIRECT_PERIOD_MS=25`, up from 60/20 on the Thor). If it still crackles, DroidDeck's documented
  fallback is `WINE_AUDIO_DRIVER=pulse` + `PULSE_LATENCY_MSEC=60` in its Game environment. No older DXVK is
  pinned: nothing ties it to this crackling, and ClownDR2Fix needs a recent DXVK.
* `DXVK_CONFIG=d3d9.maxFrameRate = 60`: some gameplay runs too fast above 60 FPS.
* Off the Record: `UseMultiCore = false` in `rendersettings.ini` fixes the endless loading screen at Case 7-4.
  Only an existing key is changed, keeping the file's own spacing.
* **Controller fix**: downloads [ClownDR2Fix](https://github.com/Clownacy/ClownDR2Fix) v1.5.0.1 from its
  GitHub release, checks its SHA-256, and copies its 4 files into the game folder, with
  `WINEDLLOVERRIDES=dinput8=n,b` for that game. Without it, the games only detect an official Xbox 360 pad.
  Nothing is bundled with this app, and revert removes exactly the files it added.

### Disgaea 2 PC (495280)

* Pins the game to DroidDeck's default Proton (`droiddeck-compat/games.json`), so the Windows build runs. The
  Linux build reads controllers through Steam game actions and loses them for some players.
* Forces Steam Input on (`UseSteamControllerConfig=2`) and selects Steam's stock gamepad layout, which turns
  DroidDeck's Steam Deck pad into an Xbox pad. No keyboard mapping.
* `PROTON_SPOOF_STEAMINPUT_VIDPID=1` gives that pad an Xbox 360 ID, on Proton builds that support it.
* Speed: FEX Performance without TSO, `ZINK_DESCRIPTORS=auto`, `ZINK_DEBUG` unset, threaded GL and no vsync wait.
* Screen fill is set in the game: Settings > PC Settings > Screen Size > Fullscreen A.
* Resets `game.cfg` in the game folder once, in case it holds a wrong button map (revert restores it). Saves are
  not touched. The details show the current `game.cfg` and the layout Steam has selected.

### Disgaea 4 Complete+ (1233880) and Disgaea 5 Complete (803600)

64-bit Direct3D 11, both capped at about 60 fps by the game. Settings are based on player reports
([Disgaea 4](https://www.protondb.com/app/1233880), [Disgaea 5](https://www.protondb.com/app/803600)), not measured on a Thor.

* FEX: Performance + TSO.
* Disgaea 4: vsync off (`DXVK_CONFIG=dxgi.syncInterval = 0`), because of stutter and a shaking picture with it on.
* Disgaea 5: `SkipMovie=1` in the game's `config.ini`, because the opening movie causes crashes and stutter.
* **Loading fix**, only for an endless loading screen: `PROTON_NO_ESYNC=1 PROTON_NO_FSYNC=1`
  ([Proton issue 5164](https://github.com/ValveSoftware/Proton/issues/5164)).
* **Flicker fix** (Disgaea 5), only for flickering maps: `WINE_CPU_TOPOLOGY=4:4,5,6,7`.

### Sky: Children of the Light (2325290)

Online-only, Vulkan, 64-bit.

* **"Connect to the internet to continue playing"**: Wine reports internet only when a network adapter has a
  gateway. Android keeps its default route out of the table DroidDeck 0.8.0085 reads, so games can be told
  there is none. DroidDeck fixed this in [#3213](https://github.com/Droid-Deck/DroidDeck/pull/3213),
  [#4738](https://github.com/Droid-Deck/DroidDeck/pull/4738) and
  [#4744](https://github.com/Droid-Deck/DroidDeck/pull/4744). That this is what stops Sky is a match by symptom, not
  confirmed with the game.
* The details say whether the installed DroidDeck has the fix, and open DroidDeck's Updates page when it doesn't.
  Preview builds share the Stable version name, so the APK's checksum is looked up in DroidDeck's public build
  catalog (`needsBuild` in `games.json`).
* FEX: Performance + TSO.

### de Blob (532320) and de Blob 2 (563190)

32-bit Direct3D 11 ports with no frame rate cap. Settings are based on ProtonDB reports, not measured on a Thor.

* FEX: Performance + TSO. `DXVK_CONFIG=dxgi.maxFrameRate = 60` saves battery and heat.
* Logo movies in `Data/Movies` are renamed (revert puts them back).
* de Blob: `PROTON_FORCE_LARGE_ADDRESS_AWARE=1`, which Valve's own compatibility data also sets for it.
* de Blob 2: a larger DirectAudio buffer, since players report crackling.
* de Blob 2 **Audio fix**: replaces `blob_vo_inkd` with `blob_vo_none` in `Game.fev` and `Game_Low_Memory.fev`
  ([PCGamingWiki](https://www.pcgamingwiki.com/wiki/De_Blob_2#Looping_inked_audio)), so the inked voice no longer loops
  forever. Same length, and revert undoes only the places it changed.

## RAM fix (root): loading-screen kills on the AYN Thor

On the Thor, Android's memory guard (lmkd) can kill DroidDeck on a loading screen while RAM still shows as
free. The GPU asks for memory faster than Android can clear its file cache, and Qualcomm keeps 2–3 GB of RAM
switched off until pressure has already started. See
[DroidDeck #3324](https://github.com/Droid-Deck/DroidDeck/issues/3324).

The **RAM fix** row runs that issue's script, [AynRamScript](https://github.com/asa07-salihg/AynRamScript) 9.0
(MIT; `dropcache_body.sh` and `dropcache_tuning.sh` from its `auto` package, unchanged in `app/src/main/assets/ramfix/`).
It runs as root, in plus mode, while DroidDeck (or DroidBridge Launcher, when installed) is open:

* It drops clean file cache before it piles up, with limits for the device's RAM size (8, 12 or 16 GB).
* It switches the parked RAM on in the zone the GPU can use.
* It gives that RAM back about 30 s after the game closes, or when stopped, so Qualcomm's power saving can park it
  again during sleep.

ThorFixer writes its part of `dropcache.conf` (merged in, so other settings already there are kept): the apps to watch, plus `NOTIFY=off`, since ThorFixer shows the state instead of
AynRamScript's own notification. Starting stops any copy that's already running first, like AynRamScript's own start
does. Stop also sends TERM, so it doesn't wait out a 30 s idle check. A reboot stops it.

* **With Magisk `su`:** Start and Stop run it directly.
* **Without:** the app writes `Download/ThorFixer/ddh_ramfix_start.sh` (and `_stop.sh`). Run it from
  **Settings > Handheld Settings > Run Script (as Root)**. That runner sends one line at a time, so the script
  is a list of short commands that rebuild the two files in `/data/local/tmp` from base64 pieces.
* **Start at boot:** adds one line, `sh /data/local/tmp/ddh_ramfix.sh > /dev/null 2>&1 &`, to `/data/boot_start.sh`, which
  AYN's root service runs at every boot. It's added only once, and anything else in that file is kept. **Don't start at boot**
  removes only that line (`sed -i /ddh_ramfix.sh/d`).
* **Log:** `ddh_ramfix.sh` copies the script's log every 10 s into the app's own folder and
  `Download/ThorFixer/ramfix_log.txt`. The row shows whether it is running, and **View log** shows the
  latest lines.

## DroidBridge Launcher file access fix (root)

Files copied into `Android/data/ca.dnamobile.droidbridgelauncher` with a PC, a file manager or another app keep
the copier as their owner. The launcher can read them but not write them, so mods can't save their configs
(`Permission denied` / `AccessDeniedException` in the log), and packs with FerriteCore crash at Bootstrap with a
`ClassCastException` in `StateHolderImpl.populateNeighbors`.

**Fix file access** runs [`tfx_owner.sh`](app/src/main/assets/launcherfix/tfx_owner.sh) as root on that whole folder:

* `chown -R` to the launcher's own user (from `/data/data/<package>`) and its Android/data group,
* `chmod -R u+rwX,g+rwX`,
* `restorecon -R` to put back the SELinux labels.

DroidBridge is found under any package name its builds use (the store's `ca.dnamobile.droidbridgelauncher`, the
developer's `.debug` / `.obfdebug` builds, or an app named "DroidBridge Launcher"), using Android's
`QUERY_ALL_PACKAGES` permission (granted at install for a sideloaded app). The details show which package it found,
and the button stays usable even if nothing is found, because the root script checks again itself.

It deletes and moves nothing. Run it again after copying more files in. With Magisk `su` it runs directly.
Without, the app writes `Download/ThorFixer/tfx_fix_droidbridgelauncher.sh` for **Settings > Handheld Settings >
Run Script (as Root)**, built the same way as the RAM fix's script. The result (which items it changed) is shown under
**View result** and saved as `Download/ThorFixer/owner_fix_ca.dnamobile.droidbridgelauncher.txt`.

## Root: Magisk, Shizuku, or the Run Script helper

The **Root access** row at the top of Thor fixes shows which route works right now, and what to do when none does:
allow ThorFixer in Shizuku, start Shizuku as root, allow it in your root manager, or set up the root helper. ThorFixer
tries `su` even when it's not at one of the usual paths, because KernelSU and APatch only show it to apps they allow.

ThorFixer's root fixes use the first of these that works:

1. **Magisk-style `su`**.
2. **Shizuku running as root.** This means Shizuku started from a root shell (for example `adb root` then its
   start command) or from a root manager. ThorFixer asks for Shizuku permission on first launch, or when a fix needs it,
   and then runs its scripts through Shizuku. If Shizuku runs as the adb user (wireless debugging), it can't change other
   apps' files, so ThorFixer says so and uses the helper below.
3. **The Run Script root helper** below.

### Run Script root helper

Without Magisk, ThorFixer's DroidBridge fixes run through a small root helper,
[`tfx_agent.sh`](app/src/main/assets/launcherfix/tfx_agent.sh). The first time a fix needs root, ThorFixer writes
`Download/ThorFixer/tfx_setup_root_helper.sh` and asks you to run it once with **Run Script (as Root)**. Then you come
back to ThorFixer, and the fix carries on by itself. The setup adds the helper to `/data/boot_start.sh`, so AYN's pservice
starts it as root after every boot too.

The helper only watches ThorFixer's own `Android/data/com.goob.ddhelper/files/root` folder, which other apps can't write
to. It looks for `job_<action>.args` files and accepts only the known actions (`owner`, `neoforge`, `ping`). Every value
must be a plain word, and the package must be DroidBridge's. It runs the scripts ThorFixer keeps in that folder, so
ThorFixer updates reach it without another setup, and it updates itself from there the same way. ThorFixer waits for
each job's report and shows it. With the helper set up, the RAM fix also starts, stops and turns start-at-boot on or off through it, with no
Run Script file each time. The helper only takes jobs from the ThorFixer that set it up (its user id is saved at setup). If that app is
gone and another one has its package name, the helper removes itself. **Remove root helper**, in the DroidBridge
fixes' details, takes it out of boot and stops it; so does `sh /data/local/tmp/tfx_agent.sh uninstall` as root.

## Repair NeoForge install (root)

NeoForge's installer has to build some jars on the device: the patched Minecraft client
(`libraries/net/minecraft/client/<mcp>/…-srg.jar`, `-extra.jar`) and `neoforge-<v>-client.jar`. When DroidBridge's
own install or **update loader** fails, those never appear. Every mod then reports `minecraft` and `neoforge` as
`[MISSING]`, and the launch stops with `NoSuchElementException: No value present` in `DisplayWindow.updateModuleReads`.

**Repair NeoForge** asks for the instance's NeoForge version. ThorFixer then saves two files in its own `Android/data/…/files/root` folder:
the official installer from maven.neoforged.net (checked against the maven's SHA-256), and the Android build of OpenJDK 21
that DroidBridge also runs, from [AngelAuraMC's release](https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/tag/download_jre21).
The Java is pinned by SHA-256 and repacked from `.tar.xz` to `.tar.gz`, because Android has no xz. ThorFixer uses its own
copy because the Thor's Run Script can't see inside DroidBridge's private folder. As root,
[`tfx_neoforge.sh`](app/src/main/assets/launcherfix/tfx_neoforge.sh) unpacks the Java into `/data/local/tmp/tfx_jre21`
and runs the installer in `--install-client` mode straight into DroidBridge's `.minecraft`. If Android won't start that
Java directly, it retries through `/system/bin/linker64`. It removes the desktop-launcher leftovers the installer adds
(`launcher_profiles.json`, `versions/neoforge-<v>`) when it created them, then runs the file access fix. The report is saved
as `Download/ThorFixer/neoforge_repair_<package>.txt`. Without Magisk it goes through the root helper above. On arm64, Android tags heap pointers in programs started from a shell, and OpenJDK aborts on them (exit code 134 or
135). Like DroidBridge's own installer run, the script preloads DroidBridge's `libdisable_heap_tagging.so`, which ThorFixer
copies from the installed DroidBridge APK, so nothing of DroidBridge's is redistributed.

## Install and update with Obtainium

In Obtainium, tap **Add app** and enter:

```
https://github.com/goob472/droiddeck-thor-helper
```

No account or token is needed. Obtainium picks up each new release as an update.

Every push to `main` builds a signed APK and publishes it as a GitHub Release (`v1.0.<build>`).

## Testing on an emulator

`fakedroiddeck` is a test-only app that installs as `com.droiddeck.launcher` and exposes a seeded,
fake DroidDeck folder through a documents provider, the same way DroidDeck does. With it, the folder picker,
game detection, apply and revert can all be tested on an emulator. It is never released.

```bash
./gradlew :app:assembleDebug :fakedroiddeck:assembleDebug
```

## Building locally

```bash
./gradlew testReleaseUnitTest assembleRelease
```

Without a `signing.properties` file, the build is signed with the debug key.

## Icons

Icons are [Phosphor Icons](https://phosphoricons.com) 2.1.2 (Fill), MIT licence, bundled in `app/src/main/assets/icons`.
