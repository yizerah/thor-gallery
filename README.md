# Thor Gallery

The simplest landscape photo and video gallery for AYN Thor.

![Albums and photos on the top screen](img/gallery.png)

## Features

- Album hide, copy/move/share
- Photo crop and rotate, video trim
- Shows two-screen captures across the top and bottom screens
- Controller support

Requires Android 13 or later. Tested only on the AYN Thor.

Download the APK from [Releases](../../releases).

## Build

With JDK 17+ and the Android SDK (platform 35):

```sh
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```