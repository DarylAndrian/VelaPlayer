# VelaPlayer agent instructions

- Version: v1.1.1
- Updated: 2026-12-19
- Combined from [daryl-storage `docs/agents_md_v1.0.0.md`](https://github.com/DarylAndrian/daryl-storage/blob/main/docs/agents_md_v1.0.0.md) and this repository's current VelaPlayer conventions.
- Daryl will add or refine rules over time. Follow the rules below until then.

VelaPlayer is a standalone Android app for saving YouTube, Instagram, and Dailymotion media on the phone, then playing it offline. Downloads stay on the device. There is no account server. See [README.md](README.md) for setup and [CHANGELOG.md](CHANGELOG.md) for shipped notes.

## Rule 1: Versioning

- Every update, small or big, must bump the version.
- Write versions as `v{x}.{y}.{z}`:
  - `x`: very big update.
  - `y`: feature-level update.
  - `z`: bug fix or small addition.
- This file follows the same scheme.
- Apply the same bump to the Android app: `versionName` in [app/build.gradle.kts](app/build.gradle.kts), the matching `versionCode`, [README.md](README.md), and [CHANGELOG.md](CHANGELOG.md).
- The current app release is `0.3.0`.

## Rule 2: Design

Applies to VelaPlayer UI work on phone and tablet.

- Follow [docs/VELA_DESIGN_MASTER_GUIDE.md](docs/VELA_DESIGN_MASTER_GUIDE.md). Keep the Emerald Slate 60:30:10 theme: deep backgrounds (`#09090B`), slate surfaces (`#1E2230`), emerald actions (`#10B981`). Light mode uses `#FAFAFA` / `#FFFFFF` / `#10B981`.
- Reuse the existing Compose components in `app/src/main/java/com/vela/player/ui/components/` and tokens in `ui/theme/` before adding a new control.
- Always check these references for ideas.
- When Daryl says "immersive design with animation", use Lando Norris (https://landonorris.com/) as the reference.
- Other references:
  - Watermelon UI: https://ui.watermelon.sh/
  - React Spring (for animation): https://www.react-spring.dev/
  - Godly (recent.design): https://recent.design/ (godly.website redirects here)
- For icons, always use Lucide: https://lucide.dev

## Rule 3: Product behavior

Keep these behaviors unless Daryl asks to change them.

- **Library.** Keep one Room row per MediaStore item. Downloads and device files must not appear twice. Sync from MediaStore instead of appending scan results. Do not wipe stars or resume positions on a schema change; write a real Room migration.
- **Downloader.** After paste or share, inspect the link and offer the formats that link actually has. Do not present a fixed 360p / 720p / 1080p list. Label the saved file from its real resolution.
- **Instagram.** Treat a URL as Instagram only when the host is Instagram. Send session cookies only to Instagram and its CDN hosts. Keep the cookie file and library database out of backups.
- **Player.** Hold the screen on while playback is requested or Screen Lock is on. Show the system navigation bar while player controls are visible, and hide it when controls auto-hide or Screen Lock is on. Home while a video is playing enters picture-in-picture. The phone lock button keeps playback going with the screen off.
- **Platforms.** Support YouTube, Instagram, and Dailymotion. Detect a platform from the URL host, not from a substring of the path.

## Rule 4: Code and verification

- Kotlin, Jetpack Compose, Room, DataStore, Media3, Coil, and on-device yt-dlp plus ffmpeg. minSdk 26, JDK 17.
- After code changes, run `./gradlew assembleDebug testDebugUnitTest`.
- Do not commit unless Daryl asks.
