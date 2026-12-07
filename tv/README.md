# BeeSonic TV app

See [../docs/tv-app.md](../docs/tv-app.md). YouTube songs are streamed by the TV itself with NewPipeExtractor (patched jar in
`localrepo`, made by `newpipe-patch`).

```bash
./gradlew assembleDebug testDebugUnitTest
```

Tests against a real server and YouTube: `BEESONIC_TEST=http://host:port ./gradlew testDebugUnitTest`, from the
server's home network.
