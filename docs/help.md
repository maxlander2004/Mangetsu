# Mangetsu help

Mangetsu is a fork of Yokai, which is based on Mihon/Tachiyomi and Kotatsu parsers. We thank the
authors of those projects for their work.

## Getting started

- **Storage**: pick a folder in Settings → Data and storage. On an SD card, grant the folder
  through the system file picker so Mangetsu can keep read and write access.
- **Backup and restore**: Mangetsu reads Kotatsu backups and Tachiyomi/Yokai backups. After a
  restore, check the report for restored, skipped and failed entries.

## Backups

Create a backup in Settings → Data and storage → Backup and restore. Turn on automatic backups and
choose how many to keep. Android cloud backup is off; Mangetsu never uploads your library.

## Sources and source updates

Sources come from the built-in parsers and from installed extensions. The Sources tab menu shows
the active parser bundle and lets you check for a new one. Signed source updates need Android 13 or
newer. On older Android versions Mangetsu uses the built-in sources.

## Cloudflare

Some sources use Cloudflare. When a source opens, Mangetsu tries to pass the check automatically.
If it cannot, it shows the check page so you can finish it yourself. A page that says "Sorry, you
have been blocked" is a network or IP block by the site. It cannot be solved inside the app. Try
another network or wait for the block to expire.

## Source migration

Use Migrate from the library or the Sources tab to move a title to another source. Pick the new
source, confirm the match, and Mangetsu copies the read state, categories and tracking links.

## Local source

Put folders of images or archive files in the local source folder. Mangetsu reads ComicInfo.xml and
legacy JSON metadata. Settings → Advanced → Local source can also include external storage.

## Library update skipping and large updates

Mangetsu can skip entries during a library update and warns before a large update or download.
Change these rules in Settings → Library.

## Troubleshooting

Use Settings → Advanced → Dump crash logs to save a local log file, or Share source error log to
send the last source errors. Report bugs at https://github.com/maxlander2004/Mangetsu/issues with
the log attached.
