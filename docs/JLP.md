# Joint Launcher Phone (JLP)

The phone version of Joint Launcher: what it does and how to work on it. Kept by the A.R.T. Phone session. The text up
to 13/12/2026 is in `docs/_archive/JLP-archive-20261213.md`.

## What it is

It replaces Pro Launcher on the owner's POCO F5 Pro, keeping what he liked about it and matching the rest of his setup:
- Home is a centred text list of his apps, A to Z.
- Swipe up opens every app, sorted into his emoji categories, with instant search.
- Swipe right opens the widget page; swipe left opens Beeper.
- MauHome widgets give one-tap Home Assistant controls, and a push-to-talk button talks to his assistant.

| | |
|---|---|
| App name | Joint Launcher Phone |
| Package | `com.mau.hub.phone` |
| Device | POCO F5 Pro (23013PC75G), HyperOS, portrait, 3-button navigation bar. It is the only phone. |
| Code | this repository, product flavor **`phone`**, branch `phone` (its own worktree) |
| Device notes | `~/.claude/agents/art/phone.md` and `network.md` (ADB access and house rules) |

It is the third flavor of the same app (see `docs/JLT.md`, "One codebase, separate apps"). At runtime `Hub.phone`
(`BuildConfig.FLAVOR == "phone"`) switches on the phone's Home. The phone is also a touch device (`Hub.touch`), so it
shares the tablet's widgets, settings panel, icon packs, dashboard and backups.

Branches: `phone` stays separate. Shared code is cherry-picked from `redesign`. Phone-only work is not merged into
`redesign` or `main` unless the owner asks.

## Building, installing, releasing

```bash
export JAVA_HOME="<android-tools>/jdk/jdk-17.0.20.1+1"
<android-tools>/gradle-8.9/bin/gradle -p <worktree> testPhoneReleaseUnitTest
<android-tools>/gradle-8.9/bin/gradle -p <worktree> assemblePhoneRelease
adb -s <phone>:5555 install -r app/build/outputs/apk/phone/release/app-phone-release.apk
adb -s <phone>:5555 shell cmd package set-home-activity com.mau.hub.phone/com.mau.hub.MainActivity
adb -s <phone>:5555 shell input keyevent KEYCODE_HOME
```

- Run the tests and the release build as separate Gradle runs. If R8 or the dex step hits a file lock, run
  `gradle --stop` and build again.
- After every install, HyperOS may hand Home back to its own launcher: set the Home activity again and press Home.
- HyperOS refuses a FIRST install over adb (`INSTALL_FAILED_USER_RESTRICTED`, no prompt). Copy the APK to
  `/sdcard/Download/`, make the media scanner see it
  (`am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/<apk>`), and the owner
  taps it once. After that, `install -r` updates over adb work (same signing key).
- In Git Bash set `MSYS_NO_PATHCONV=1` for adb commands with phone paths, and give adb Windows paths (`C:/...`) for
  local files.
- After a reboot, adb on port 5555 only comes back once wireless debugging is on and `adb tcpip 5555` has run.
- To check the app, read its nodes from `uiautomator dump` (then delete the dump). A screenshot is fine when the
  screen itself has to be seen; delete it afterwards and never copy it anywhere.
- Signing: `release.*` lines in `local.properties` (not in git). Without them release builds stay unsigned.
- Releases are tagged `phone-vX.Y` (first: `phone-v2.2`, versionCode 8) and are not marked Latest. The public APK is
  built from a fresh clone whose `local.properties` has only `sdk.dir` and the `release.*` lines, so it carries no
  private assets or addresses. Scan it for `192.168.` and the diff for secrets before publishing. `redesign`'s
  releases also ship a phone APK with the same package and a higher versionCode; switching between them needs an
  uninstall.

## What the phone has

### Home (`Phone.kt`, `PhoneHome`)
- The flip clock in the middle (tap: clock app, hold: pick another), weather on the right, the date underneath
  (opens the calendar).
- A centred list of the Home apps, A to Z by the name shown. Entries can be text or LineX icon + name (Settings →
  Home). Category entries like `#` open All Apps on that category; Home can show a category's name or its emoji.
  Hold an entry for Rename, Change icon, Remove from Home and App info.
- Bottom shortcuts: a row of icons. Hold one to move or remove it.
- Hold empty space to open Settings. Two fingers down toggles the dock; two fingers up leaves only the clock.
- Android's status and navigation bars are hidden on Home (Settings → Screen); a swipe from the edge shows them.
- Turning the phone sideways opens the dashboard (needs auto-rotate). It is the tablet's dashboard; its tiles come
  from the git-ignored `assets/overlay.json`. "Launch" tiles open the app whose label matches.

### All Apps (`AllApps`), swipe up
- Category tabs across the top: "all" first, then each emoji category. Hold a tab for Add to Home / Name.
- Settings → Sort apps into categories: the owner's own and homelab apps go to 🏠, unknown ones to ❓.
- Search filters as you type and opens the app by itself when one is left; Go opens the first match.
- The list is centred and A to Z; its see-through level is a slider in Settings → Home (`drawer_dim`).
- Hold an app for: Add to / Remove from Home, Add to / Remove from the shortcuts, Category, Rename, Change icon, Hide,
  App info, Uninstall.
- Swipe down at the top of the list, Back or Home close it.

### Gestures (`Gestures.kt`)
- Swipe right opens the widget page, swipe left opens Beeper (`com.beeper.android`), swipe down pulls down the
  notifications, double-tap on empty space can lock the screen. Each is set in Settings → Gestures.
- While Beeper is on screen, a swipe right from the very left edge goes back Home. Settings can turn on "swipe from
  the left edge to go back" in every app.
- Both work through the accessibility service `HomeButtonService` ("Joint Launcher gestures"), which runs in its own
  process (`:home`); the app talks to it by broadcast (`watch()`, `edgeBack()`, `global()`).
- An update stops the service. `HomeButtonService.restore()` switches it back on by itself if the app holds
  `WRITE_SECURE_SETTINGS`, granted once over adb:
  `pm grant com.mau.hub.phone android.permission.WRITE_SECURE_SETTINGS` (kept across updates, lost on uninstall).
- Swipes that start on something that scrolls that way are left to it.

### Widget page (`WidgetPage` in `Gestures.kt`, `Widgets.kt`)
- It sits to the left of Home and grows downwards: a widget with no free spot goes in new rows under the rest.
  Settings → Gestures → "Widget page height" sets how many screens tall it starts (1-10, `widget_screens`, default 4
  on the phone).
- The launcher's own widgets (PTT button) are drawn in place, not through an AppWidget view.

### MauHome widget (`HaWidget.kt`, `HaTiles.kt`, shared with the tablet)
- Tiles: the owner's list lives in the git-ignored `app/src/main/assets/ha_tiles.json`, bundled into builds made on
  his PC. Without it the widget shows example tiles (`HaWidget.TILES`, format in `app/ha_tiles.example.json`).
- Tiles edited in the tile editor (Settings → MauHome widget: add, rename, reorder, remove, pick the HA entity) are
  saved on the phone and win over the bundled file. "Back to the original tiles" returns to the file.
- Tiles with a guard (strips feeding servers, the servers themselves) ask before turning off.
- Camera tiles show the latest still from `/api/camera_proxy`; tapping one opens it big, refreshing every 2 s.
- The HA token goes in Settings → Home Assistant (hidden field, no autofill, a pasted "Bearer" stripped; pref
  `ha_token`, kept out of backups). Settings → Cloudflare token holds the Access token, sent only to hosts under the
  remote HA address's domain.

### MauHome Acciones (`ActionsWidget.kt`, shared with the tablet)
- Run-once actions (automations, scripts, buttons, Flux tiles) from the git-ignored `assets/actions_tiles.json`
  (format in `app/actions_tiles.example.json`). Each tile shows what it targets; "Sin asignar" means its entity is
  missing in HA.

### Assistants (`Ptt.kt`, Jarvis/Luna widgets)
- Push-to-talk with Luna: a launcher widget that is the button itself (hold to talk, or tap and tap; slide sideways
  to cancel), one cell, in the watch's style: white robot on an orange circle, a breathing glow while listening, a
  spinner while thinking. `PttPanel` is the same pad as a floating panel.
- It runs HA's `assist_pipeline/run` (speech in, speech out). The device id comes from the git-ignored
  `assets/assistants.json` ("device_ids" by phone model, then maker). Joint Remote plays the spoken answer and the
  reaction videos it keeps on the device, beside the button.
- Chat/Voice widgets for Luna and for Jarvis, each with its own agent and voices.

### Pro Launcher import (`ProLauncherImport` in `Phone.kt`)
- Settings → Import from Pro Launcher (or Restore from a file) takes Pro Launcher's backup zip. It reads `apps.json`
  (renames, categories, hidden apps), `shared_prefs.json` (Home list, category order) and `datastore.json` (bottom
  shortcuts, right to left; the swipe-left app). Nothing else is kept: the backup also holds purchase ids.

## Settings on the phone
The tablet's panel at full width, with the tablet-only parts hidden (Accounts, Home sections, Favorite apps, sidebar
opacity, corner clock). Phone sections: Home (layout, text or icons, apps on Home, apps in the list), Gestures,
Screen, Home Assistant, Cloudflare token, Luna push-to-talk, MauHome widget, Pro Launcher, Backup.

## Tests
`ProLauncherImportTest`, `AutoCategoryTest`, `PttTest` (device id by model and maker), `ActionsWidgetTest`,
`DashboardTest`, `CfAccessTest`, `GlobalPlayerTest`, and `HaWidgetTest` in `LinksTest.kt`.

## Open, only on the owner's word
- Pro Launcher is still installed (not the default Home).
- Pro Launcher extras not copied: the screen-time figure, the calendar line under the date, Notes, Interrupt.
- Accounts (Jellyfin, Stremio, …) stay hidden on the phone.
