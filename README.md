# AstroLinux v0.4.1 — the same Ubuntu, built for mobile

**Ubuntu 24.04 LTS is now PREINSTALLED inside the app.** The official
Canonical `ubuntu-base-24.04.5-base-arm64` rootfs (28.5 MB, SHA256 verified
against cdimage.ubuntu.com) ships inside the APK. First launch shows an
Ubuntu-style welcome and sets Ubuntu up automatically — **no download tap,
ready out of the box**: real bash + `apt` (full Ubuntu archive) in proot,
no root, true `/etc`, `/usr`, `/home`, hostname `astrolinux`, user home,
DNS, apt sources, Yaru desktop config and wallpaper preconfigured.

AstroLinux is an Ubuntu-style mobile experience by Bilel Jammazi — not an
official Canonical product. Ubuntu is a Canonical trademark.

![AstroLinux Logo 2](icon-512.png)

v0.4.1: new Logo 2 icon chosen by Bilel (bold A + orbiting planet), adaptive launcher icon (anydpi-v26) + legacy mipmaps mdpi–xxxhdpi + round icon.

## Mobile Ubuntu desktop
- GNOME-style top bar: **Activities** | live clock | status → quick settings
  (real battery %, Ubuntu status, Terminal/Settings shortcuts)
- Ubuntu dock (left, 52dp touch targets, haptics, running dots, minimize on
  re-tap) + Show Applications grid with search pill
- Apps as Ubuntu windows: Terminal / Files / Software / Settings — drag by
  header, – minimize, □ maximize, × close, smooth open animations
- Desktop clock/date widget + Ubuntu status pill, real generated
  aubergine/orange wallpaper (bundled, not code-drawn)
- First-run welcome card with live setup progress + checklist

## Install on phone (exact test)
1. Install `astrolinux-v0.4.1.apk` (**30 MB** — bigger because Ubuntu is
   inside; Android 8.0+, arm64). Updates over v0.4.0/v0.3. New Logo 2 launcher icon (bold orange A + orbit, adaptive icon all densities).
2. Open it. Welcome appears and **Ubuntu sets itself up automatically**
   (progress bar, ~1 min, no download). Wait for "Ubuntu ready".
3. Terminal now runs real Ubuntu: `cat /etc/os-release`, `apt update`.
4. Tap **Install Desktop apps** (~250 MB, Wi-Fi, keep app open) — this is
   the XFCE + Yaru graphic desktop packages; they are NOT preinstalled
   (would make the APK ~280 MB), everything else is preconfigured so it
   is ready the moment apt finishes.
5. Tap **Open Ubuntu Desktop** (or type `desktop`): real XFCE/Yaru X11
   desktop full-screen. Tap = click, drag = drag, long-press = right-click.

Send a screenshot if any step fails, with the last log lines.

## Why XFCE+Yaru, not GNOME Shell?
GNOME Shell needs systemd, logind and a GPU compositor — in proot it fails
or crawls. XFCE+Yaru is the smooth Ubuntu desktop route (Andronix-style):
real Ubuntu, real X11 apps, Ubuntu look, fast on a phone. GNOME *apps*
can still be `apt install`ed. The AstroLinux shell itself is GNOME-style.

## Verified before building
- Bundled rootfs SHA256 `a91d5a93…f05914f2` matches Canonical's SHA256SUMS
  for ubuntu-base-24.04.5-base-arm64; build script re-verifies every build
  (and re-downloads at build time only if the asset is missing).
- Extracted the rootfs back out of the finished APK on host:
  `PRETTY_NAME="Ubuntu 24.04.5 LTS"`, aarch64 bash + apt present,
  `ubuntu.sources` apt config present. Extracted size ~103 MB.
- APK: `com.bilel.astrolinux` v0.4.1 (code 5), minSdk 26 / targetSdk 28
  (deliberate, Termux approach — Android 10+ blocks exec from app storage
  at targetSdk 29+), signed v2+v3 verified, badging checked, rootfs +
  proot (aarch64/armv7/x86_64) + wallpaper assets present in APK.
- Non-arm64 phones: welcome offers the one-time ~30 MB Ubuntu download
  for their CPU instead (armhf/amd64) — same setup after.

## Honest limits of v0.4.1
- **Not phone-tested yet** — Oppo install + auto-setup + desktop apt
  install are Bilel's test above. Desktop apt (~250 MB) not host-tested
  (host egress blocks archive.ubuntu.com).
- Graphic desktop packages are a one-tap download, not preinstalled.
- No GPU acceleration / systemd / kernel modules — proot userland only.
- `preview-mobile-v04.png` / `preview-logo2-v041.png` are UI/logo previews render with the real bundled
  wallpaper, not a device screenshot.

## Roadmap
- v0.5 SSH server, code-server, one-tap dev stacks (Python/Node/gcc)
- v0.6 GPU acceleration (virgl), more desktop apps, landscape polish

## Build
`python3 tools/build_apk.py` (aapt2 → javac → d8 → zipalign → apksigner,
no Gradle). Signing key in `android/key.keystore`, password in
`android/keystore-password.txt` (chmod 600) — back both up, never commit
or share. Source zip excludes keystore/password, build output and the
28.5 MB rootfs asset (build script fetches + verifies it). proot GPL-2.0.
