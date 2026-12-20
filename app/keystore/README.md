# Local release keystore

This folder is gitignored. Do not commit keystores here.

For local release builds, place your keystore file in this folder and point Gradle at it
via environment variables or Gradle properties:

- `KEYSTORE_FILE` - path to the `.jks` / `.keystore` file (for example `app/keystore/mangetsu.jks`)
- `KEYSTORE_PASSWORD` - keystore password
- `KEY_ALIAS` - key alias
- `KEY_PASSWORD` - key password

If these are not set, release builds fall back to debug signing automatically.

## Security note

The previously committed `app/keystore/mangetsu.jks` used the password `mangetsu` for every
value. That keystore is already public on GitHub, so anyone can sign APKs with it. If you
want a truly secure release key, generate a NEW keystore, back it up offline, and update the
GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).

Important tradeoff: changing the signing key makes Android treat the new APK as a different
app from the old one. Existing users would need to uninstall and reinstall (losing their
library unless they export/import a backup), and the in-app updater would stop working for
them. Do not change the key silently; tell users first.
