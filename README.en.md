<p align="center"><img src="docs/banner.svg" alt="Rixu Shouji — efficient, simple and reliable, fun to customise" width="100%"></p>

<p align="center">
  <a href="https://github.com/yuwayao9/rixu-shouji/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/yuwayao9/rixu-shouji?style=flat-square&color=c2503e"></a>
  <img alt="Platform" src="https://img.shields.io/badge/Android%20%7C%20Windows%20%7C%20Web-2b2620?style=flat-square">
  <img alt="Offline first" src="https://img.shields.io/badge/offline--first-no%20account-b08d57?style=flat-square">
  <a href="LICENSE"><img alt="License CC BY-NC 4.0" src="https://img.shields.io/badge/license-CC%20BY--NC%204.0-78716c?style=flat-square"></a>
  <a href="https://github.com/yuwayao9/rixu-shouji/stargazers"><img alt="Stars" src="https://img.shields.io/github/stars/yuwayao9/rixu-shouji?style=flat-square&color=d9a441"></a>
</p>

<p align="center"><a href="README.md">简体中文</a> · <a href="README.zh-TW.md">繁體中文</a> · <b>English</b> · <a href="README.ru.md">Русский</a> · <a href="README.ar.md">العربية</a></p>

<h3 align="center">Every day, clearly arranged.</h3>
<p align="center">Today · Lists · Habits · Notes · Stats · Settings — six pages for daily life, fully offline, your data stays yours.</p>

<table align="center">
  <tr>
    <td align="center"><a href="https://github.com/yuwayao9/rixu-shouji/releases/download/v5.2.8/rixu-shouji-5.2.8.apk"><b>⬇ Android APK</b></a><br><sub>v5.2.8 · 28.3 MB · self-signed</sub></td>
    <td align="center"><a href="https://github.com/yuwayao9/rixu-shouji/releases/download/v5.2.8/rixu-shouji-setup-5.2.8.exe"><b>⬇ Windows installer</b></a><br><sub>v5.2.8 · 90.6 MB · unsigned</sub></td>
    <td align="center"><a href="src/index.html"><b>Single-file web version</b></a><br><sub>Open in a browser · works offline</sub></td>
  </tr>
</table>

<p align="center"><sub>Current version <b>5.2.8</b> (build 50209 · versionCode 10099 · data schema v7) · <a href="https://github.com/yuwayao9/rixu-shouji/releases/tag/v5.2.8">Release notes</a> · <a href="CHANGELOG.md">Changelog</a></sub></p>

## ✨ What's new in 5.2.8

|  |  |
|---|---|
| 🖥️ **Real Windows desktop UI** | Sidebar + multi-column + Ctrl K search + shortcuts, no copied phone bottom bar; responsive |
| ⏰ **Strong focus-end alert** | Looping alarm + strong vibration + full-screen notice on phone; looping chime + banner + taskbar flash on PC; stop silences instantly |
| 🔔 **Task-alarm sync** | Add registers, delete/complete cancels, edit reschedules; companion size remembered, Daily You/diary removed |
| 🗄️ **Backup centre** | Automatic daily backups, keeping **280 copies** before rotating the oldest automatic ones; searchable, categorised history; import diff preview with an automatic restore point |
| 🌊 **Focus Live Update** | The fluid-cloud capsule countdown refreshes every second from the same source as the in-app timer — no more stuck numbers; pause freezes, resume recalculates; closing focus no longer opens the system clock, white noise stops/resumes with focus |
| 📝 **Notes in sync** | Today collection and notes wall share one data source: view all, new notes on top, empty drafts cleaned up, counts always agree |
| 🧸 **Acrylic companion** | 11 humanoid + 8 pixel transparent poses hanging at the screen edge without covering buttons; in-app / floating window / home widget in sync; bring your own image and name |

## 📱 Screenshots

<table>
  <tr>
    <td align="center" width="33%"><img src="screenshots/v525-today.jpg" alt="Today"><br><b>Today</b><br><sub>Lunar calendar · important days · top tasks</sub></td>
    <td align="center" width="33%"><img src="screenshots/v525-list.jpg" alt="Lists"><br><b>Lists</b><br><sub>List / timeline / board / quadrants / projects</sub></td>
    <td align="center" width="33%"><img src="screenshots/v525-notes.jpg" alt="Notes"><br><b>Notes</b><br><sub>Text · voice · photo · checklist, one tap</sub></td>
  </tr>
  <tr>
    <td align="center" width="33%"><img src="screenshots/v525-habit.jpg" alt="Habits"><br><b>Habits</b><br><sub>No penalties — miss a day, just come back</sub></td>
    <td align="center" width="33%"><img src="screenshots/v525-focus.jpg" alt="Focus"><br><b>Focus</b><br><sub>Drag the dot to set duration · white-noise playlists</sub></td>
    <td align="center" width="33%"><img src="screenshots/v525-settings.jpg" alt="Settings"><br><b>Settings</b><br><sub>Themes · font size · companion, all yours</sub></td>
  </tr>
</table>

<p align="center"><sub>Real 5.2.8 renders with demo data. No personal information.</sub></p>

## 🧩 Features

|  |  |
|---|---|
| ☀️ **Today** | Week calendar with lunar dates and solar terms, important-day countdowns, top tasks, today's timeline; one-sentence entry parses "meeting tomorrow 9am" |
| ☰ **Lists** | Five views, counted filters, multi-select and long-press menus; time, reminders, repeats, priority |
| ✓ **Habits** | Weekly goals, streaks, strength, heatmap; anti-guilt by design — no punishment, no shame resets |
| 📝 **Notes** | Its own bottom-bar page: text / voice / photo / checklist start directly; pin, search, categories, notes wall |
| ◉ **Focus & stats** | Statistics-style dial, drag to set duration with a tick vibration each minute; synthesised white noise plus local-audio playlists |
| ⚙️ **Fully customisable** | Themes, font-size slider, density, background, companion look and name, home widgets — no preset companion name, you name it |

### System integration (Android)

- **Two-way calendar sync** with a dedicated system calendar.
- **Silent reminder registration**: notifications ring on time without opening the system clock; full task names shown.
- **Fluid cloud / Live Updates**: focus countdown on the island, in sync every second.
- **Home widgets & shortcuts**: today, notes and companion in several sizes; quick-settings tile and edge shortcuts.

### 🤖 External AI calling (no built-in AI)

Rixu Shouji has **no built-in AI and stores no API keys**. An external AI assistant calls the app through three channels:

| Channel | How it works |
|---|---|
| `rixu://` deep links | An external AI generates a link; you confirm, then tasks/notes are written |
| Share receiver | Share text from other apps, turn it into a task or note in one step |
| Local API | `127.0.0.1:18765`, off by default, token required, localhost only |

> The "AI Call Centre" (tool registry, per-caller scopes, audit & undo, encrypted relay) is in **preview and not shipped in 5.2.8**; the HarmonyOS version is a skeleton, also unreleased.

### Local plugins

Declarative, no remote code, only for real gaps: course-table import, backup reminder, one-sentence parsing, companion workshop.

## 🔒 Data & privacy

- **Offline-first, no backend, no account, no analytics or ad SDKs.** The author collects nothing.
- Data lives in on-device IndexedDB: main store (schema v7), a separate backup store, and a local-audio store.
- **Backup centre**: daily snapshots kept to 280; manual / pre-import / pre-upgrade / pre-delete backups never rotate; deleting tasks never touches stored backups. Uninstalling or clearing data removes in-app backups — export a file for long-term keeping.
- Optional encrypted export (PBKDF2-SHA256, 600k iterations + AES-256-GCM); import merges per item or replaces wholesale, always leaving a restore point first.
- Details: [PRIVACY.md](PRIVACY.md) · [SECURITY.md](SECURITY.md).

## ⬇️ Install

### Android

Download [rixu-shouji-5.2.8.apk](https://github.com/yuwayao9/rixu-shouji/releases/download/v5.2.8/rixu-shouji-5.2.8.apk) and install; upgrades keep your data. Package `app.rixu.plan.exp`, **self-signed, not on any app store** — an "unknown source" prompt is expected. Only download from this repo's Releases and verify the hash.

### Windows

Download [rixu-shouji-setup-5.2.8.exe](https://github.com/yuwayao9/rixu-shouji/releases/download/v5.2.8/rixu-shouji-setup-5.2.8.exe) and run it (per-user install, no admin needed); upgrades keep your data. **The installer is unsigned** — if SmartScreen appears, confirm the source and choose "More info → Run anyway". Requires the Edge WebView2 Runtime.

### SHA-256

| File | SHA-256 |
|---|---|
| `rixu-shouji-5.2.8.apk` | `81baaaa8eb304608783fc4a9488520788b186b1953568a8f675fffa288de2645` |
| `rixu-shouji-setup-5.2.8.exe` | `cc26a11c61e8c4b2b5e501549dec3e8b82d4d570975aa4a5ccd015d433c35664` |

## 🛠️ How it's built

A single-file web core with two native shells; Android and Windows share the same UI:

| Part | Notes |
|---|---|
| `src/index.html` | The single source file, ~409 KB / 4,924 lines: all six pages and business logic |
| Android | Java native layer (WebView bridge, notifications / Live Updates, calendar sync, alarms, floating companion, widgets), zero Kotlin |
| Windows | .NET 8 + WebView2 host, NSIS installer; most of the size is the self-contained runtime |
| Data | Local IndexedDB, no backend; white noise is synthesised live, no bundled music files |

Build instructions: [docs/BUILDING.md](docs/BUILDING.md). Companion/character binary assets are not part of the source snapshot — bring same-named files when building from a clone (see [docs/ASSETS.md](docs/ASSETS.md)); the app falls back gracefully without them.

## 🗺️ Roadmap & known limits

- AI Call Centre (security first: default deny, per-caller scopes, signed anti-replay commands, audit & undo) — in preview.
- HarmonyOS version — skeleton stage, not yet compiled on device.
- No cloud sync (migrate via backup files); no iOS / macOS / Linux builds yet.
- Android reminders depend on OEM battery policies; Windows reminders need the app running.

## 🤝 Contributing

Issues and PRs welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). **Every major update rewrites the README in all five languages** (简体中文 / 繁體中文 / English / Русский / العربية) with fresh real-render screenshots. That is a standing rule of this repo.

## 📄 License

[CC BY-NC 4.0](LICENSE) (Attribution–NonCommercial). No commercial use without prior written consent from the author, yun (yuwayao9); for commercial licensing, open an Issue titled "商用授权". The name "日序手记 / Rixu", the icon and the companion character are not covered by the license; derivatives must rename and re-icon.
