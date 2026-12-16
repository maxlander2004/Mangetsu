# Parser bundles

Mangetsu loads Kotatsu parsers from a verified bundle file. The app keeps one verified downloaded copy and falls back to the parsers it was built with.

## Bundle entry point

The bundle contains `org.koitharu.kotatsu.parsers.core.ParsersBundleImpl`. The app loads it with `DexClassLoader`, checks `apiVersion`, and uses it as the active `ParsersBundle`.

## Verification

Before loading, the app checks size, SHA-256, the Ed25519 signature, API version, and minimum app version. A bundle that fails any check is marked bad and is not retried.

## Crash-loop guard

The app writes the bundle version it is loading. If the same version is still marked as loading on the next start, that bundle is marked bad and the app falls back.

## Old versions

After a bundle loads, the app deletes the other stored bundle folders. A bundle is used only when its version is higher than the active bundle and higher than the bundle built into the app.

## Updates

`ParserBundleUpdateWorker` checks the configured manifest URL every 6 hours on unmetered networks. A newer verified bundle is stored for the next app start. The app does not hot-swap running code.

## Status and manual check

In the Sources tab (Extensions sheet), the overflow menu has **Sources bundle**. It shows the active bundle, the version built into the app, the last check time, and a stored bundle that needs a restart. **Check now** runs the same check as the background job and reports the result in a snackbar.

## Remaining work

- Ship and copy an embedded bundle in `assets/parser-bundle/`.
- Remove the direct Kotatsu dependency from `:app` after migration.