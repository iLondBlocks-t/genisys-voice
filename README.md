# genisys-voice

Update feed for the modified Minecraft PE 0.14.3 client (voice chat plus in-app updater).

- `version.json` is read by the game. When its `versionCode` is higher than the installed app, the game offers an Update button. It downloads the APK from the release, checks the sha256 and the signing key, then opens the Android installer.
- APKs are attached to the releases of this repo.
- `client-source/` holds the Java source of the voice client and the updater.

To publish an update: build the APK with a higher versionCode (same signing key), attach it to a new release, then change `version.json`.
