# Talk Dock for Android

Open `client/` in Android Studio with JDK 21 and Android SDK 36.
The app supports Android 8.0 (API 26) and later. Run the commands below
from `client/`. On Windows, use `.\gradlew.bat` in place of `./gradlew`.

## Run locally

Start the [Django server](../README.md#run-locally) on port 8000.
The debug build uses `http://10.0.2.2:8000/api/` on the Android emulator.
Include `10.0.2.2` in `DJANGO_ALLOWED_HOSTS` as shown in [.env.example](../.env.example).

```sh
./gradlew :app:installDebug
```

For a USB device with debugging enabled, forward the device port to the host
and install a debug build with the local API URL. Repeat the forwarding step
after reconnecting the device.

```sh
adb reverse tcp:8000 tcp:8000
./gradlew :app:installDebug -PtalkDockApiUrl=http://127.0.0.1:8000/api/
```

## Build both APKs

Set `PUBLIC_ORIGIN` to the backend's HTTPS origin, such as `https://talkdock.app`,
in the repository-root `.env` or the shell. The shell value takes precedence.
Gradle appends `/api/`.

```sh
./gradlew :app:assembleApks
```

The [build task](app/build.gradle.kts) writes both files to
`app/build/outputs/apk/distribution/`.

| File | Server |
| --- | --- |
| `talkdock_local_dev.apk` | Emulator host or the `talkDockApiUrl` override |
| `talkdock.apk` | HTTPS server from `PUBLIC_ORIGIN` |

Both builds use the development signing certificate and share the default
application ID `kr.talkdock.app`. Installing one replaces the other.

## Firebase

For push notifications, register `kr.talkdock.app` in Firebase, place
`google-services.json` in `client/app/` and rebuild the app. Enable the FCM
HTTP v1 API and run the [push worker](../README.md#services) with credentials
for the same project. Grant notification permission on the device.

Local builds work without the configuration file. For a separate debug
installation with `-PtalkDockDemo=true`, register `kr.talkdock.app.memorydemo`
in Firebase and include the matching client configuration.

## Tests

Run JVM tests, lint and device-test compilation with the Gradle wrapper.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

For device tests, start an emulator and a local Django server with a test
database and media directory. [ApiRoundTripTest](app/src/androidTest/kotlin/kr/talkdock/app/ApiRoundTripTest.kt)
creates accounts, a family room and posts on the configured server.

```sh
./gradlew :app:connectedDebugAndroidTest
```
