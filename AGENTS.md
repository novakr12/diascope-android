# AGENTS.md — Diascope Android

Architecture map for agents working in this repo. Read this before editing.

## Package layout

`app/src/main/java/io/github/novakr12/diascope/`

| File | Role |
| --- | --- |
| `GalleryModel` | ViewModel owning the Phone & Computer shelves; exposes state to UI, triggers loads. |
| `Phone` | `Gallery` implementation for the on-device photo library. |
| `Computer` | `Gallery` implementation for the peer/server-served library. |
| `Photos` | Photo metadata plus packed column arrays (`int[]`/`float[]`) used for layout. |
| `Timeline` | Timeline ordering + packed column-array layout math shared by both shelves. |
| `TimelineView` | Custom virtualized canvas view: draws only visible columns, handles multi-select and favorite badges. |
| `Viewer` | Full-screen photo view: zoom/pan gestures, video playback, star toggle. |
| `StageView` | The canvas/gesture surface backing `Viewer` (transform matrix, scale/pan/video frame). |
| `FavoritesStore` | Private `SharedPreferences` persistence for starred/favorite item ids. |
| `QrScannerActivity` | QR pairing flow that resolves the Computer endpoint. |
| `MainActivity` | Entry point, hosts the shelf UI and navigation into `Viewer`. |

## Data flow

- `GalleryModel` -> `Phone` / `Computer` (`Gallery` interface) -> `Photos`.
- `Photos` + `Timeline` produce packed column arrays; `TimelineView` renders them
  on a virtualized canvas, so layout work stays O(visible columns).
- Selection and favorite state live in the ViewModel; `FavoritesStore` is the only
  write path (private prefs), never the photo libraries.

## Invariants

- **Platform theme only.** No AppCompat theme attributes: never use `?attr/...`
  in layouts/styles — use `?android:attr/...`. Do not add AppCompat widgets that
  require theme attrs.
- **Strictly read-only on photo libraries.** Never delete, move, rename, or write
  to MediaStore or any photo directory. Favorites go to `FavoritesStore` only.
- **Keep `make check` passing** before committing (`testDebugUnitTest` + `lintDebug`).

## Commands

```
make lint   # ./gradlew --no-daemon lintDebug
make test   # ./gradlew --no-daemon testDebugUnitTest
make check  # ./gradlew --no-daemon testDebugUnitTest lintDebug
make build  # ./gradlew --no-daemon assembleDebug
```

## Conventions

- Kotlin/JVM, no new third-party deps without reason.
- Prefer minimal diffs; match existing naming and file boundaries.
- Network/decoding work stays off the main thread.
