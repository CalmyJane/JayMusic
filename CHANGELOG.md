# Changelog

All notable changes are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- Select several songs: long-press a song, then tap more (a number shows the order). The bar on
  top plays them, selects all shown songs, and its ⋮ menu offers shuffle, play next, queue, add
  to a playlist or a new playlist (in the selected order) and download. The selection stays while
  you change the search, so songs of several artists from all folders can be collected. With one
  song selected, ⋮ opens its usual menu (rating etc.); back ends the selection.
- The folder view follows the sort menu (A–Z, newest / oldest, best rated, most played): sub
  folders are ordered by name, their newest / oldest song, average rating or plays, songs by the
  chosen sort. A Play / Shuffle bar on top of each folder plays everything in it in that order;
  the folder menu's play options use the same order.
- Ratings sync with DS audio (Audio Station): ratings from the NAS are taken over, ratings given
  in JayMusic are sent to the NAS; the latest change wins. Runs on connect, on library sync and
  a moment after rating a song (Settings › Ratings with DS audio to sync now). Ratings given in
  JayMusic before this version are sent on the first sync.
- CalmyJane logo in the app bar, on the lock screen player, as app icon and status bar icon.
- "Show" filter in the sort menu: all, on this phone, synced (downloads allowed) or never
  downloaded; applies to the song list and the folder view.
- Cloud toggle on every song and folder: crossed out = never downloaded, with check = on the
  phone, outline = may be downloaded; tap to switch. The ⋮ buttons are gone (long-press opens
  the menu).
- Folder menu (long-press in the folder view): play, shuffle play, play next, add to queue,
  add all to playlist (or a new playlist named after the folder), download to phone now, never
  download / allow download. Songs get "download to phone now" as well.
- Error report in Settings (last crash or handled error, with copy button) for bug reports.
- "Never download" per folder (cloud icon in the folder view) and per song (song menu); existing
  copies are deleted, and it can be switched back at any time.
- Swipe up on the big player reveals the library; pull down at the top of a list brings the
  player back. The "Lock player" button in the bottom navigation is gone.
- Gear button in the big player opens the settings.
- After unlocking, the player hides more reliably (and without a flash) when the app was not
  open before locking.
- Big full screen lock screen player, opened via a full screen notification when the screen is
  turned on during playback; setup page with permission checklist, preview and a log of recent
  attempts. Android's own lock screen controls cannot be enlarged by apps.
- QuickConnect IDs can be entered as internet address.
- Tapping the connection card shows the error for every address tried.

### Changed
- The big player and the normal view are one app in the recent apps list again (the player was
  shown as a second entry with only the app icon). Back in the big player goes to the library.
- Big player: a slim handle with an arrow between previous and next squeezes the controls down
  (smaller buttons, longer song list) and back up. Whenever the player comes on screen, e.g. on
  the lock screen, it starts with the big buttons.
- The big player is now the app's main screen: opening the app (also coming back to it) shows
  it, and locking the phone while JayMusic is on screen brings it back on the lock screen and
  after unlocking, without pressing the lock player button first. Library, playlists and settings
  open with the new library button at the top, by swiping up (when unlocked) or with back.
  It also appears on the lock screen when the app is in the background (minimized) and while
  music is paused, as long as there is a queue. After unlocking it stays only if JayMusic was open
  before locking; otherwise it goes to the background and the home screen or previous app is
  back. Tapping an empty area no longer closes it.
- "Previous" goes back through the songs really played, with and without shuffle, also to songs
  that were skipped or that are no longer in the queue (they are put back before the current
  song, so "next" returns to where you were).
- Lock screen queue: separator lines between songs, the playing song is highlighted, rows are a
  bit lower; the list uses the full screen width without a rounded frame. Offline, songs that are
  not on the phone are dimmed with a crossed-out cloud (they would be skipped).
- Bottom navigation: lock player button moved to the far left (lock player, library, playlists,
  settings).
- Shuffle keeps a fixed random order: the upcoming songs stay put while skipping (before, they
  could change after every skip). Turning shuffle off goes back to the list's order (the library
  sort it was started with); turning it on again gives a new random order.
- Lock screen player: always portrait; new order from top to bottom: header with the current
  time, rating, queue, seek bar, previous/next, play/pause.
- Lock screen queue: swipe a song to the left to remove it. The long-press menu now has the
  rating and "play next", and a long press no longer also starts the song.
- Player bar at the bottom: shuffle, previous, play, next and repeat, a seek slider (also while
  paused) and a lock button that opens the big lock screen player (it then stays on the lock
  screen after pressing the power button).
- Lock screen queue: long song names scroll; hold and drag to reorder (auto-scrolls at the
  edges, works with shuffle); hold without moving for a menu (play now, add to playlist, never
  download, remove from queue). The progress bar is now a seek slider.
- Lock screen player: no title header (it is in the queue), previous/next moved to the top,
  more room for the queue.
- Library: slim icon bar (songs/folders, sort and filter menu, search) instead of search
  field, chips and play/shuffle buttons; denser song list.
- Lock screen player redesigned after car-mode players: huge previous/next at the top, queue
  ("up next") in the middle, a wide play/pause bar with small shuffle/repeat toggles, quick
  search (play now, play next, add to playlist), add current song to playlist and rating.
  Swipe up to unlock, tap an empty area to close.
- "Play next" now really plays next when shuffle is on.
- Shuffle is a pure on/off switch: it no longer starts a new song, and tapping a song no longer
  turns it off. With shuffle on, *previous* returns to the songs actually played before.
- Previous/next are pinned to their places in the system media controls.
- Settings redesigned as a clean list of equally sized rows; server account on its own page.

### Fixed
- Tapping a song in the lock screen queue could start a different song when the queue had
  changed in the meantime; taps during scrolling or on the line between two songs are ignored.
- A song picked in the queue (or via "play now") that took more than 8 s to start streaming was
  replaced by the next downloaded song, which looked like a random song was started. Picked songs
  are now never skipped for starting slowly. A tap only counts if the list did not move between
  pressing and releasing.
- A picked song that failed to play was replaced by the next downloaded song anywhere in the
  (shuffled) queue. Now it is retried once, then only the song right after it is tried; offline,
  a picked song that is not on the phone pauses instead of jumping away. Every automatic skip and
  every queue tap is written to the error report (Settings) so remaining jumps can be traced.
- Tapping a song in a list or playlist could start a different song: while the app was still
  (re)connecting to the NAS it counted as offline and started the first downloaded song instead,
  and a stream request with an expired NAS session failed at once, so the player jumped to the
  next downloaded song. Streams now wait for the login (up to 15 s) and log in again once when
  the session expired; while connecting, songs are not treated as unavailable; a tapped song that
  really cannot play shows a message instead of starting another one.
- A tapped song that failed to stream started a chain: the next song was tried, failed as well,
  and then the player jumped to the next downloaded song, wrapping around to the top of the list,
  so it was always the same song. Now a picked song is retried once after 1.5 s and then stays
  stopped with an error message (app and lock screen) instead of another song starting. Automatic
  skips no longer wrap around to the top of the queue unless repeat all is on.
- Fast taps on the lock screen player (shuffle, queue) could crash the app: the queue view, drag
  and drop and all player commands now tolerate a queue that is changing at the same moment.
- Pressing shuffle crashed the app: shuffle no longer rewrites the whole queue, it only sets the
  play order.
- Songs marked "never download" that were playing or queued at that moment are now also deleted
  from the phone as soon as they are no longer in use.
- Swiping the paused player notification away removes it for good (it came back once before):
  the playback service now shuts down when stopped; the queue is restored on next start.
- Shuffle/repeat on the lock screen player have a larger touch area, so a slightly-off tap no
  longer counts as "tap empty area" and closes the player. Reordering the queue for shuffle can
  no longer crash the app.
- Layout no longer jumps: the mini player, the connection card, the sync status and the rating
  row in the player always keep the same size.

## [0.1.0]

### Added
- Synology File Station connection with home/internet addresses, 2-factor login and device token.
- Library scan of configurable music folders; tags read from files during playback.
- Playback service with lock screen / notification controls including shuffle and repeat.
- On-device song cache with storage limit, worst-rated-first eviction and folder exclusions.
- Prefetching of upcoming songs, offline fallback and stall watchdog.
- Ratings, playlists, search, sorting and folder browsing.
- Background sync via WorkManager.
- Black and white high contrast theme (dark default, light, system).
- CI pipeline: unit tests, lint, APK builds; test pre-release for every push (old ones pruned),
  final release for `v*` tags.
