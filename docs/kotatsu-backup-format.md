# Kotatsu `.bk.zip` backup format

This note describes the format the app writes and reads. It comes from a real Kotatsu Redo backup
(`app_id: io.github.kotatsuredo.kotatsu`, `app_version: 2049`) and from the Kotatsu Redo source
(`org.koitharu.kotatsu.backups`).

## The archive

The file is a plain zip. Each entry is a JSON **array**, has no file extension, and is named after
the data it holds. Kotatsu Redo writes these entries:

`index`, `history`, `categories`, `favourites`, `settings`, `identity`, `reader_grid`,
`bookmarks`, `sources`, `scrobbling`, `statistics`, `saved_filters`, `hidden_images`,
`dismissed`, `text_highlights`, `text_book_settings`, `reader_font`.

This app writes only `index`, `history`, `categories`, `favourites`, `bookmarks` and `sources`. It
reads `categories`, `favourites`, `history`, `index` (chapter lists, older files) and `bookmarks`;
unknown entries are ignored.

## Units

Every timeline value is **epoch milliseconds**: `created_at`, `updated_at`, `upload_date`. A real
file has `"created_at":1795536764155`. The importer also accepts seconds for old files.

## `index`

```json
[{"app_id":"io.github.kotatsuredo.kotatsu","app_version":2049,"created_at":1795536764155}]
```

## `categories`

```json
[{"category_id":1,"created_at":1738933819332,"sort_key":0,"title":"Read later",
  "order":"NEWEST","track":true,"show_in_lib":true}]
```

`category_id` is the id used by `favourites`. The importer maps it to the position of the category
in the sorted list.

## `favourites`

One row per manga **and** category. A manga in two categories has two rows. `category_id: 0` means
"no category".

```json
[{"manga_id":-7981168258834647823,"category_id":1,"sort_key":0,"pinned":false,
  "created_at":1793920216093,
  "manga":{"id":-7981168258834647823,"title":"A Regressor’s Tale of Cultivation",
    "alt_title":"","url":"/manga/a-regressors-tale-of-cultivation/",
    "public_url":"https://aquareader.org/manga/a-regressors-tale-of-cultivation/",
    "rating":0.96,"nsfw":false,"content_rating":"SAFE",
    "cover_url":"https://aquareader.org/…webp","large_cover_url":null,
    "state":"ONGOING","author":"Amazing","source":"AQUAMANGA",
    "tags":[{"id":-4298579520776692364,"title":"Action","key":"action",
             "source":"AQUAMANGA","pinned":false}]}}]
```

Notes:

- `manga.id` and `manga_id` are the same value.
- `url` is the source-relative url, `public_url` the full address.
- `source` is the Kotatsu parser name in upper case (`AQUAMANGA`), not the app's source name.
- Tags are objects. Older backups use plain strings; the reader accepts both.
- A manga object holds no chapters.

## `history`

One row per manga, with the last-read chapter.

```json
[{"manga_id":-8786124055329242503,"created_at":1795381437789,"updated_at":1795505503540,
  "chapter_id":-1297520453474159243,"page":2,"scroll":1745.0,"percent":0.37480316,
  "chapters":254,"manga":{…}}]
```

- `chapter_id` is the Kotatsu id of the chapter (see below).
- `page` is the last page read in that chapter.
- `percent` is the progress of the **whole manga** from 0 to 1: 0.3748 with 254 chapters means
  95 chapters read. Kotatsu Redo does not store read flags, so this fraction is the only carrier of
  the read position.
- `chapters` is the number of chapters known at backup time.
- `manga` is required by Kotatsu Redo.

## `bookmarks`

```json
[{"manga":{…},"tags":[…],"bookmarks":[{"manga_id":…,"page_id":…,"chapter_id":…,"page":…,
  "scroll":…,"image_url":"…","created_at":…,"percent":…}]}]
```

A bookmark points at an image page id that only Kotatsu's own reader creates. This app cannot
produce that id, so it writes an empty list and does not guess entries.

## `sources`

```json
[{"source":"AQUAMANGA","sort_key":0,"used_at":1795259022040,"added_in":701,
  "pinned":true,"enabled":true}]
```

`source` is the parser name. Kotatsu enables every entry with `enabled: true`. The app writes one
entry per parser used by the exported manga.

## Ids

A Kotatsu id is a hash of the parser name and the source-relative url:

```kotlin
var h = 1125899906842597L
sourceName.forEach { h = 31 * h + it.code }
url.forEach { h = 31 * h + it.code }
```

`sourceName` is the parser name (`AQUAMANGA`), `url` the source-relative url. The app uses the same
helper on export and import (`KotatsuUid`), so a chapter keeps its id when Kotatsu fetches it again.

## What a restore can recover

- Library entries, titles, authors, tags, status, covers and categories: yes.
- Read position: yes, from `history.percent` and `chapters`, as a position in the chapter list.
- Chapters themselves: no; Kotatsu re-fetches them.
- Bookmarks and per-chapter read flags: no.
