# Changelog

## 0.3.0 — 2026-12-19

Library sync, real download formats, and player lock / Home behavior.

- The library stays in sync with MediaStore, so a download and a device scan no longer create two copies of the same file
- Deleted or moved device files drop out of the gallery, and Remove from library no longer comes back on the next sync
- Paste or share a link to see the video and audio formats that link actually offers, then pick one; the saved file is labeled with its real resolution
- Sharing a link into a closed app waits for the download engine, and rotating the phone no longer re-analyzes the same link
- Home while a video is playing opens picture-in-picture, and locking the phone keeps playback going with the screen off
- The system navigation bar stays visible while player controls are showing
- The screen stays on while playback is requested or Screen Lock is on
- Instagram cookies stay on Instagram hosts, and the cookie file and library database are left out of backups
- Dismissing a download while it is processing no longer crashes the app

## 0.2.1 — 2026-11-26

Fixes Dailymotion streaming.

- Watch now no longer stalls at 0:00: streams now use the chosen quality's own playlist instead of the master playlist, which Dailymotion refused without its session cookies
- When a stream can't start, or an expired stream link can't be refreshed, the player now shows why instead of failing silently

## 0.2.0 — 2026-11-25

Dailymotion support, with ad-free streaming.

- Paste, share, or tap a Dailymotion link (video, dai.ly short, embed, and geo-player links) and VelaPlayer opens it in the downloader
- "Watch now · no ads" streams the video straight from its HLS stream, with seeking, speed control, and picture-in-picture
- Expired stream links are refreshed once automatically and playback resumes where it stopped
- Dailymotion videos download as 360p, 720p, 1080p, or audio only, and show a Dailymotion label in the gallery
- Clearer errors: an out-of-date yt-dlp engine now says so and points to Settings → Update yt-dlp engine, and network failures are called out separately
- Added HLS playback support (Media3 HLS module) to the player

## 0.1.0 — 2026-11-22

First public release of VelaPlayer.

- Combined YouTube and Instagram downloader for 360p, 720p, 1080p, audio only, and Instagram photos
- Share-sheet import, in-app Instagram login, and a foreground download notification
- Offline gallery that opens on starred items, with search, type filters, and a device video scan
- Offline player with a seek bar, labeled 10-second skips, and double-tap seek on the left and right halves
- Previous and next controls, plus a queue that plays in order, shuffles, or repeats the current video
- Playback speeds from 1x through 10x, a screen lock, picture-in-picture, and a rotate button
- Light and dark Emerald Slate theme
