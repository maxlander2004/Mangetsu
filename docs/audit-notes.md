# Audit notes

## lateinit presenter fields that can be read before onCreate finishes

- `MangaDetailsPresenter.manga` and `MangaDetailsPresenter.chapterSort`: loaded in `onCreate`.
  `onCreateLate` now waits for `initDone` before it reads `manga` or chapters. The
  `MangaDetailsController` getter returns null while `manga` is not initialized.
- `BrowseSourcePresenter.source`: set from its constructor before `onCreate`. `pager` is set in
  `onCreate` and only used after the view is attached.
- `EditMangaDialog.manga`: set from bundled id with `runBlocking` in the restored-dialog constructor.
  This dialog is only restored while the details screen is alive.

## Remaining main-thread blocking

- `Downloader.createComicInfoFile` still reads categories with `runBlocking`; downloads run on
  `Dispatchers.IO`, not the main thread, so this is not a UI block.
- `Migrator.awaitAndRelease` and startup migrations keep `runBlocking` because App.onCreate must
  finish the migration before the first screen opens.
