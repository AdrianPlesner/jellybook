# Jellybook

[![CI](https://github.com/AdrianPlesner/jellybook/actions/workflows/ci.yml/badge.svg)](https://github.com/AdrianPlesner/jellybook/actions/workflows/ci.yml)
[![Release APK](https://github.com/AdrianPlesner/jellybook/actions/workflows/release.yml/badge.svg)](https://github.com/AdrianPlesner/jellybook/actions/workflows/release.yml)

An Android audiobook player and ebook/comic reader for [Jellyfin](https://jellyfin.org). Built with Kotlin, Jetpack Compose
and Media3.

Download the latest APK from the [releases page](https://github.com/AdrianPlesner/jellybook/releases).

## Features

- Signs in to a Jellyfin server and lists every item in libraries with content type **Books** (Jellyfin's `AudioBook` items).
- Plays audiobooks in the background with a media notification, lock-screen controls, Bluetooth/headset buttons and 30 second skip buttons.
- **Chapters** for m4b files. Jellyfin's own chapter list is used when the server extracted one (Jellyfin 10.9+). Otherwise the
  app reads the chapter markers straight from the file with HTTP range requests: both QuickTime chapter tracks (`tref/chap`)
  and Nero `chpl` atoms are supported, so no full download is needed. Chapter-relative scrubbing, previous/next chapter and
  a highlighted chapter list.
- **Multi-file books.** A folder holding one audio file per chapter is presented as a single book: the files are laid end to
  end on one timeline, each file becomes a chapter, and scrubbing, skipping, bookmarks, the sleep timer and downloads all
  work in book time rather than file time. Playback runs on across file boundaries without a pause. A file that carries its
  own chapter markers contributes those instead of one chapter for the whole file.
- **Progress is stored on the Jellyfin server**, so it follows you across devices and shows up in Jellyfin's own UI. No plugin
  is required, see below.
- **Offline listening.** Download a book to the device (Media3 download cache, resumable, with a progress notification) and
  play it without a connection. Progress recorded offline is queued and published to the server when the network is back.
  Downloads are Wi-Fi only by default: on mobile data the app shows the book's size and asks whether to use mobile data or
  wait for Wi-Fi, and a download started on Wi-Fi pauses if the phone falls back to mobile data and resumes on Wi-Fi.
- **Conflict handling.** If the server position moved while this device had unsynced progress (you listened elsewhere in the
  meantime), the app shows both checkpoints and asks which one to keep.
- **Named bookmarks** per book, synced through the user's Jellyfin display preferences so they also follow you across devices.
- **Sleep timer**: stop after N minutes, or at the end of the current or any later chapter.
- **Library views.** Sort by recently played, title, author, or release date in either direction, and optionally group by
  author with a heading and count per author. The choice is remembered.
- **Custom lists.** Put books into lists of your own and filter the library to one with a tap. Lists are stored on the
  server, so they follow you to another device.
- **Tabs and selection.** Tabs show all books, or only audiobooks, ebooks or comics. Long-press any book to start a
  selection, tap more to add or remove them, and act on all of them at once: add to or remove from a list, mark as
  finished or not started, download, or remove from the device.
- Playback speed 0.75x to 2x, remembered between sessions.

### Reading

- **Ebooks and comics** from the same libraries: Jellyfin's `Book` items in **EPUB**, **PDF**, **CBZ** and **CBR** (RAR4 and
  RAR5) appear next to the audiobooks. The format comes from the file extension, and a comic is opened by what its bytes
  say, so a CBZ renamed to `.cbr` still works. Tapping one downloads the file to the device and opens it; it then reads
  offline. Files over 15 MB ask first on mobile data.
- **EPUB**: paged or **infinite scroll** (every chapter in one continuous column), font size, line spacing, margins, the
  book's own font or a serif or sans override, and free text and background colours with presets (Night, Red, Grey, Dusk,
  Sepia, Day). Table of contents, a seek slider over the whole book and the chapter shown in the footer.
- **PDF**: paged or continuous scroll with pinch zoom (pages re-render sharp after zooming). Pages can be **recoloured** so
  white paper becomes the reader's background and black ink its text colour.
- **Comics**: page by page, vertical scroll (webtoons), or **panel by panel**: the app finds the panels of each page by
  cutting along its gutters and zooms from one panel to the next, blacking out the rest of the page. Pages with no gutters
  fall back to the whole page. Right-to-left reading for manga.
- **Made for the dark.** The reader is always dark-themed and opens on warm grey text on black. Nothing flashes white
  while a book loads. The brightness slider goes below the screen's minimum backlight by laying a black veil over the
  page, images and comic pages can be dimmed, the system bars are hidden, volume keys turn pages, and the screen is
  allowed to sleep after ten minutes without a page turn.
- **Reading position** is saved on the device and synced to the server, so it follows you to another device; a finished
  book is marked played in Jellyfin.

## How progress is stored (why no plugin is needed)

Jellyfin already keeps a per-user `PlaybackPositionTicks` for every item and treats `AudioBook` items as resumable. Jellybook
reports playback exactly like the official clients do (`/Sessions/Playing`, `/Sessions/Playing/Progress`,
`/Sessions/Playing/Stopped`), so the server shows the book as "now playing", counts plays and marks it played at the end.

Jellyfin's audiobook heuristics round positions inside the first five minutes down to zero and mark the book played in the
last five minutes. To keep the exact position anyway the app additionally writes it through `POST /UserItems/{id}/UserData`
(Jellyfin 10.10+). On older servers that endpoint is skipped and the session reports alone apply.

Bookmarks live in `GET/POST /DisplayPreferences/jellybook?client=jellybook` under `CustomPrefs["bookmarks.<itemId>"]`, the
same per-user key/value store the web client uses for its settings.

### Custom lists

Lists live in the same per-user display preferences as bookmarks, under `CustomPrefs["booklists"]`, holding the app's own
book ids.

Jellyfin's playlists would have been the obvious home, and they do accept audiobooks, but adding a folder to one expands it
into the files inside. A multi-file book would then appear as a row per file rather than as one book, so a list of books
could not be represented. Storing book ids keeps a book a book, at the cost of the lists not appearing in Jellyfin's own
interface.

### Multi-file books

Jellyfin has no concept of a multi-file audiobook: a folder of mp3s becomes one `AudioBook` item per file, and there is
nowhere to store a position for the book as a whole. So the app keeps its own book-level position on the device, and on the
server it writes the position to the file that holds it while marking the files before it played. Reading it back is the
reverse: the book position is the most recently played unfinished file plus its offset, or the start of the first unplayed
file. Jellyfin's own UI then shows a sensible played count for the folder, and other clients resume in the right file.

Grouping walks the library top down, because grouping a flat item listing by parent id would be wrong: Jellyfin parents a
single-file book directly to the library root, which would merge every such book into one. A folder of folders is a level
of organisation to descend into, up to three levels deep.

A folder of audio files is ambiguous, though: it can be one book split across files, or several complete books sharing a
folder. Jellyfin cannot say which, so the files' own metadata decides:

| Signal | One book split into files | Separate books |
| --- | --- | --- |
| Album tag | every file carries the book's title | each file carries its own title |
| Chapter markers | the files have none of their own | each file has its own |
| Track numbers | numbered in sequence | absent |

Album and track numbers outweigh chapter markers, because a long book is sometimes split into a few files that each keep
their own chapters. With no metadata at all, files under about 70 minutes are treated as parts of one book and longer ones
as separate books.

### Reading positions

Jellyfin has no position field for ebooks, so the reader keeps its own: a format-specific locator (EPUB chapter and
in-chapter progression, PDF page, comic page and panel) with the overall progression and a timestamp, stored in the same
display preferences under `CustomPrefs["reading.<itemId>"]`. The newer of the local and server copies wins. When the
progression passes 99.5 % the item is also marked played through `POST /UserItems/{id}/UserData`, so Jellyfin's own UI shows it read.

### Sync rules

Every position update is written to a small local store first, flagged as pending until the server confirms it. When the
network returns the pending entries are compared with the server:

| Server position since our last sync | Result |
| --- | --- |
| unchanged (or only rounded by Jellyfin's heuristics) | local position is pushed |
| equal to the local position | nothing to do |
| moved to something else | a conflict is recorded and the user picks a checkpoint |

## Requirements

- Android 8.0 (API 26) or newer.
- Jellyfin 10.9 or newer. 10.10+ for exact positions inside the first/last five minutes.
- The audiobooks must be in a library whose content type is **Books**. Files in a Music library are `Audio` items, which
  Jellyfin does not treat as resumable.

## Building

```bash
./gradlew :app:assembleDebug
```

The debug APK ends up in `app/build/outputs/apk/debug/`. Unit tests (chapter parser) run with `./gradlew :app:testDebugUnitTest`.

Toolchain: Gradle 9.7, AGP 9.4 (built-in Kotlin), compileSdk 37, JDK 17+.

### CI and releases

- `CI` (`.github/workflows/ci.yml`) runs the unit tests and builds a debug APK on every push to `main` and every pull
  request. The APK is available as a workflow artifact.
- `Release APK` (`.github/workflows/release.yml`) runs when a GitHub release is published (or manually via
  *Run workflow* with an existing tag). It runs the tests, builds a minified release APK with `versionName` taken from the
  tag and `versionCode` from the run number, and attaches `jellybook-<tag>.apk` to the release.

#### Signing

Releases are signed with a stable key, so each release installs as an update over the previous one. Verify a downloaded
APK with `apksigner verify --print-certs jellybook-<tag>.apk`; the certificate is

```
CN=Jellybook
SHA-256: 9E:82:EB:D3:BE:50:E1:E8:93:1F:31:61:CA:F1:AF:22:AF:C7:D0:7D:5C:62:DA:E3:E6:9E:58:63:D2:34:17:41
```

Signing reads four repository secrets: `RELEASE_KEYSTORE_BASE64` (the keystore, base64 encoded),
`RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. If they are absent, as in a fork, the build
falls back to the runner's debug key and names the file `jellybook-<tag>-debugsigned.apk`. Such a build installs and runs,
but every run generates a different debug key, so those APKs cannot be updated in place. To set up your own key:

```bash
keytool -genkeypair -v -keystore jellybook.keystore -alias jellybook -keyalg RSA -keysize 4096 -validity 10000
openssl base64 -A -in jellybook.keystore | gh secret set RELEASE_KEYSTORE_BASE64
```

Keep the keystore and its password backed up outside the repository. Losing them means future releases are signed with a
different key and can no longer update an installed copy of the app.

### Debug mode

The overflow menu on the library screen has a **Debug mode** toggle, off by default. With it on, a book that reports no
chapters also shows the parser's own trace: where `moov` was found, whether the child walk covered it, the chapter list
sizes, the track count, the chapter-track references and the sample count. That line is what turns "no chapters" into a
diagnosis. With it off, only the plain reason is shown.

### Adding chapters to a book that has none

Some audiobooks ship without markers, so there is nothing for Jellyfin or any player to navigate by. The fix belongs in the
file, and `tools/add-chapters.py` does it without re-encoding the audio:

```bash
tools/add-chapters.py book.m4b --list                      # what it has now
tools/add-chapters.py book.m4b --chapters chapters.txt     # write markers from a list
tools/add-chapters.py book.m4b --every 15m --replace       # or evenly spaced, in place
```

A chapters file is one marker per line, a timestamp then a title:

```
00:00:00 Opening
01:12:30 The Harbour
2:05:00  Night Watch
```

It writes a Nero `chpl` atom and a chapter track, which is what both Jellyfin and this app read, then verifies the result
by reading the atoms back and refuses to touch the original if anything is missing. `--replace` keeps the original beside
it as `.backup`. ffmpeg is used from `PATH` when present, otherwise it runs inside the `jellyfin/jellyfin` image, so Docker
alone is enough. Rescan the library afterwards so Jellyfin picks the markers up.

### Diagnosing missing chapters

`tools/inspect-chapters.py <server> <user>` reports, per book, how many chapters the server extracted and what the file
itself carries: a Nero `chpl` atom, a QuickTime chapter track, or an iTunes free-form tag such as OverDrive's MediaMarkers.
It reads a handful of byte ranges rather than downloading anything, and says which of the cases a book falls into, so "the
file has no markers" can be told apart from "the app cannot read them".

It prompts for the password rather than taking it on the command line, and hides titles, tag values and file sizes so its
output can be pasted into a bug report. Add `--show-titles` when you want the names too.

```bash
tools/inspect-chapters.py http://jellyfin.local:8096 me --title "Book name"
```

### Test server

`tools/dev-jellyfin.sh` starts a throwaway Jellyfin in Docker with two generated m4b books (chapters and covers included),
plus an EPUB, a PDF and two comics from `tools/make-sample-ebooks.py`, completes the setup wizard and creates a Books
library. From the Android emulator sign in with `http://10.0.2.2:8096`,
user `test`, password `test`.

## Project layout

```
app/src/main/java/dk/azp/jellybook/
  AppContainer.kt              hand-wired dependencies
  data/jellyfin/               thin OkHttp + kotlinx.serialization client for the Jellyfin REST API
  data/BookRepository.kt       walks the Jellyfin item tree into books, single-file and multi-file
  data/chapters/               MP4 chapter parser (chpl + chapter tracks) and the chapter repository
  data/progress/               progress sync: live reporting, offline queue, conflict detection
  data/bookmarks/              bookmark merge/sync through display preferences
  data/downloads/              Media3 DownloadManager wrapper and offline catalogue
  data/local/                  DataStore-backed tables (session, progress, catalogue, bookmarks, reading positions, reader settings)
  data/reading/                reader settings, page recolouring, reading-position sync
  data/reading/epub/           EPUB container/OPF/navigation parser
  data/reading/comic/          CBZ/CBR archives and the panel detector
  playback/                    MediaSessionService, ExoPlayer, progress reporter, sleep timer, download service
  ui/                          Compose screens: login, library, book player, dialogs
  ui/reader/                   the reader: EPUB WebView, PDF renderer, comic pages and panel view, settings sheet
app/src/main/assets/reader/    HTML, CSS and JS that lay out an EPUB in the WebView (paged and scroll modes)
```

## Known limitations

- The library is assembled client side, so very large libraries are fetched in full rather than paged.
- Files are ordered by disc and track tags, falling back to name; a folder with neither tagged nor sortable names may order wrongly.
- Whether a folder of audio files is one book or several is inferred from tags and chapter markers, so an untagged library can be grouped wrongly.
- Chapters are read from Nero `chpl` atoms and QuickTime chapter tracks; markers held only in an iTunes free-form tag (OverDrive rips) are not read yet.
- Bookmarks are merged by id; renaming the same bookmark on two devices while offline keeps the local name.
- No Android Auto browse tree yet (the media session itself works with Auto/Wear controls).
- Ebooks and comics are always downloaded before reading; there is no streaming reader.
- EPUB scripts are stripped and fixed-layout EPUBs are shown reflowed. DRM-protected files cannot be opened.
- PDF text is rendered as images, so text cannot be selected or resized; use zoom or recolouring instead.
- Panel detection needs visible gutters. Borderless or overlapping panels fall back to the whole page.
- CBR files are unpacked to the cache on first open, which takes a moment for large archives. The sample CBR from
  `tools/make-sample-ebooks.py` is a renamed CBZ because `rar` is not free to install.
