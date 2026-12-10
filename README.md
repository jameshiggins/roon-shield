# roon-shield

A native **Android TV** app for the **Nvidia Shield** that acts as a **Roon remote**, redesigned for
the Shield game controller / D-pad. It controls existing Roon output zones via Roon's official
**Extension API** (WebSocket + MOO protocol) with a Roon-styled, controller-first UI.

> **Scope:** control-only remote for *existing* Roon endpoints. See **API limitations** below.

## Features

- **Discovery & pairing** — finds Roon Cores on the LAN via SOOD; one-time "Enable" in Roon Settings.
  Manual host:port entry fallback. Token persisted for **silent reconnect** on launch.
- **Local library** — Roon's API does not say where an album is stored, so "local" comes from the
  files: `scripts/local-albums.ps1`, run daily on the PC that serves the music folder, lists the
  albums in it and pushes the list over adb into the app's files folder
  (`Android/data/com.roonshield/files/local-albums.json`); `roon/LocalAlbums` matches library rows
  against it. `-Install` (elevated) registers the daily task. With no list on the device the app
  falls back to excluding the albums in a linked streaming service's own library (TIDAL / Qobuz),
  which misses streaming albums that were never favourited.
- **Home** — "Today's Albums": a daily sample drawn only from the local library; if neither the
  list nor the streaming fallback can be read, Home shows a message instead of a sample that might
  include streaming albums. It opens as a **shelf** of records
  seen spine-on (`browse/ShelfView`): sleeves standing apart in a row seen from close up, spines
  lettered with artist and title — backs showing to the left and fronts to the right (where the
  Cover Art Archive has one; the front again otherwise). The selected record is in the middle,
  pulled out of the row and shown head-on, framed. ◀/▶ slide the row (hold to riffle); OK opens
  the record, filed A–Z by artist, with its release facts and the opening of its write-up below. A
  Shelf / Crate / Grid toggle switches view and is remembered.
- **Albums** — the library as a **crate** to flick through (◀/▶ flick, hold to riffle; ▼ for the
  letter dividers; OK opens the record) with release facts and write-ups alongside; a Crate / Grid
  toggle switches to the dense grid and is remembered.
- **Browse everything** — Albums, Artists, Genres, Composers, Playlists, Live Radio, plus the generic
  Browse tree — through one unified browser with grid / circular / color-tile / list layouts and
  album/artist/playlist **detail** pages (header art, Play actions, track lists).
- **Album & artist write-ups** — an album's or artist's page carries a scrollable pane (▶ from the
  tracks) with release facts and the Wikipedia articles for the album and its artist. See
  **Album & artist information** below for where this comes from and how it is kept correct.
- **Action sheet** — selecting a track/album/genre opens a native-style sheet with the actions Roon
  provides: **Play Now / Play Next / Add to Queue / Start Radio / Shuffle** (+ **Add to Listen Later**).
- **Search** — full Roon search with categorized results.
- **Queue** — now-playing pin, stats, play-from-here, transport + shuffle/repeat.
- **Now Playing** — blurred album backdrop, large type, a focusable D-pad scrubber, shuffle / prev /
  play / next / repeat / Roon Radio, and an **Up Next** panel.
- **Listen Later** — app-local bookmarks (persisted); entries re-resolve via Search.
- **Zones & volume** — a footer bar with a zone/volume overlay (switch active zone, adjust volume/mute).
- **Controller mapping** — D-pad focus (per-level auto-focus, focus-grouped rail); global media keys +
  gamepad Y (play/pause), L1/R1 (prev/next), FF/RW; keep-screen-on so the Shield daydream won't steal
  focus while the remote is on screen.

## API limitations (by design of Roon's public API — not app gaps)

- **No "play to this device":** the Shield can't be made a Roon playback endpoint (needs RAAT /
  "Roon Ready", partner-only, not in the public API). The app controls *other* Roon zones.
- **No stream path / format / quality:** the Extension API's Transport `now_playing` object exposes
  **no** codec, sample-rate, bit-depth, or signal-path fields (confirmed in `node-roon-api-transport`).
  So the signal-path / quality readout from the official app can't be reproduced here.

- **No review / biography / credits text:** the native app's album reviews and artist bios are not
  in the Extension API. See the next section for what stands in for them.
- **No album artist on a playing track:** `now_playing` carries only the track's credit line
  (performer plus writers and guests). The album's artist is recovered by searching the album.

## Album & artist information

Roon's API gives no descriptive text, so it comes from **Wikipedia** (`wiki/`), with rules that put
being right ahead of always having something to show:

- A page is only shown as what it is. Every candidate is classified — album, artist, song, other —
  from its short description and opening sentence, so an album lookup can't return the artist's
  biography, a song of the same name, or a different record, and vice versa. No match means "no
  article", not a near miss.
- The **artist is resolved through the album**: the album article's Wikidata item names its
  performer, which tells namesakes apart (the French duo Air, not the Japanese singer).
- **Release facts** (date, label, genre, producer, length) are read from the album article's
  infobox, not from Wikidata's claims, which mix in reissues and are frequently wrong.
- **Artist lines** follow the Roon app: an album's artist is the album artist. Roon's track-level
  line appends writers and guests ("Big Thief / Adrianne Lenker"); Now Playing and the footer show
  the album's artist instead, and album track rows name an artist only when it isn't the album's.

## Architecture

- `app/src/main/java/com/roonshield/roon/` — pure-Kotlin Roon client (JVM-unit-testable): `moo/` MOO
  wire codec + dispatcher, `SoodDiscovery`, `RoonCore` (connect/register/token, generation-guarded
  reconnect), `services/` Transport/Browse/Image, `RoonRepository` (StateFlows), `BrowseSession`
  (isolated per-screen cursors via `multi_session_key`), `BrowseHeuristics`, `RoonPrefs` (DataStore).
- `app/src/main/java/com/roonshield/ui/` — Jetpack **Compose for TV**: `RoonApp` (nav rail + footer +
  zone overlay), `browse/LibraryBrowser` (the one browse surface + action sheet), plus Home / Search /
  Queue / Now Playing / Listen Later / Settings / Connect screens and shared `components/`.
- `app/src/main/java/com/roonshield/wiki/` — `WikipediaService` (album / artist articles),
  `AlbumInfobox` (release facts from the article's infobox), `AlbumFactsService` (facts + the album's
  Wikidata performer).
- `app/src/test/` — MOO codec, SOOD parsing, ZoneReducer, model JSON, ReconnectPolicy, MOO dispatch,
  BrowseHeuristics, ListenLater serialization, crate filing, artist credits, and the Wikipedia
  classification / infobox parsing unit tests. These run on the desktop JVM, whose regex engine is
  more lenient than Android's (ICU): escape every `]` and `}` in a pattern, even where Java allows
  them bare, or it compiles in the tests and crashes on the Shield.

## Prerequisites

- JDK 17, Android SDK (platform 34, build-tools 34.0.0). This machine: SDK at `C:\Android`.
- A Roon Core on the same network.

## Build, test, deploy

```powershell
./gradlew.bat assembleDebug        # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew.bat testDebugUnitTest    # all JVM unit tests
./scripts/deploy.ps1 -ShieldIp <shield-ip>   # adb connect + build + install + launch
```

**First run only:** in any Roon remote open **Settings → Extensions** and click **Enable** next to
**Roon Shield**. The app then connects and lists your zones (subsequent launches reconnect silently).

## Status

Runs on the Nvidia Shield against a live Roon Core: silent reconnect, browse with real library data,
action sheet (Play Next / Add to Queue / Start Radio / Shuffle), Listen Later, now-playing, zones,
persistent footer. A stable single connection (generation-guarded reconnect). See
[`FEATURES_TODO.md`](./FEATURES_TODO.md) for remaining polish.
