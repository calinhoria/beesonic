# Releasing

GitHub Actions does the building: `CI` on every push and pull request, `Release` on a tag.

## Once: the signing key for the apps

Android only updates an app with a new version signed by the same key. Make one, and **keep a copy somewhere safe**;
if it is lost, users have to uninstall to update.

```bash
keytool -genkeypair -keystore beesonic.jks -alias beesonic -keyalg RSA -keysize 4096 -validity 10000
```

Then add two repository secrets:

```bash
base64 -i beesonic.jks | gh secret set BEESONIC_KEYSTORE_BASE64
```

```bash
gh secret set BEESONIC_KEYSTORE_PASSWORD
```

Never commit the key.

A phone or TV that has a build made on your own computer is signed with a different key: uninstall it once before
installing the released one.

## Each release

1. Update `versionName` and `versionCode` in `android/app/build.gradle.kts` and `tv/app/build.gradle.kts`, the version
   in `server/internal/api/api.go`, the one in both installers, and `CHANGELOG.md`.
2. Push, and wait for `CI` to pass.
3. Tag and push:

```bash
git tag v1.0.1-beta
```

```bash
git push origin v1.0.1-beta
```

A tag with `-alpha` or `-rc` in it is published as a pre-release; any other, betas included, becomes the latest release.
It comes with the server for every platform, both APKs, the installers
and `SHA256SUMS`.
