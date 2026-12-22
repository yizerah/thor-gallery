# Thor Gallery

The simplest landscape photo and video gallery for AYN Thor. Download the APK from [Releases](../../releases).

![Captures grouped by app in the Apps tab](img/gallery.png)

## Dual view

A dual-screen capture holds the top screen above the bottom one. Dual view shows it as it was on the device, the top half on the top screen and the bottom half on the bottom screen. It also works for captures from a different dual-screen device with other screen sizes, if they were made with thor-capture 1.1.0 or later.
> [!NOTE]
> To take screenshots and recordings of both screens, use [thor-capture](https://github.com/yizerah/thor-capture).

![The same capture with dual view off and on](img/dual-view.png)

In the editor, one tap cuts a photo or video down to the top or the bottom screen.

![Cropping a photo to one screen](img/crop.png)

![Trimming a video and cropping it to one screen](img/video-crop.png)

## Features

- Album hide, copy/move/share
- Photo crop and rotate, video trim
- Save edits at a lower resolution or frame rate
- Dual view, and cropping to one screen
- Browse your captures by app or game (works with [thor-capture](https://github.com/yizerah/thor-capture))
- Controller support

## Requirements

- Android 13 or later. Tested only on the AYN Thor.

## Build

With JDK 17+ and the Android SDK (platform 35):

```sh
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```