# Signing

## Security warning

The previously committed keystore `app/keystore/mangetsu.jks` used the password
`mangetsu` for the store, alias, and key. That keystore is already public on
GitHub, so anyone can sign APKs with it. Treat it as compromised.

Generate a new keystore, back it up offline, and store only its base64 form plus
the passwords in GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`). Do not commit a keystore or `keystore.properties`.

Rotating the signing key changes the app signature. Android then treats the new
APK as a different app. Existing users must uninstall and reinstall (and export
or import their library backup first), and the in-app updater stops working for
them. Tell users before you rotate the key. Android signature lineage rotation
may reduce this impact if it applies to your release setup.

## Local builds

Release builds are unsigned when no signing credentials are present. Set
`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` (or
`KEYSTORE_BASE64`) through environment variables, Gradle properties, or a
gitignored `keystore.properties` file to produce signed APKs.
