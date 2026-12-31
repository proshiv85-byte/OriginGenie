# OriginGenie

An LSPosed module that brings a genie app open/close animation to the launcher of vivo's OriginOS 7: a
window bends and pours into its icon, and back out of it. Speed, bend and stretch can be tuned in the app.

It started as a port of [OFlow](https://github.com/Kostubet/OFlow) (ColorOS); since 1.4 its shape follows
screen recordings of OriginRE's genie on OriginOS 7. It is not affiliated with vivo, OFlow or OriginRE.

Works with `com.bbk.launcher2` **17.0.0.454 and 17.0.0.473**; it has been used on one phone (V2454A) with
the latter. On another build the module checks the launcher's classes first and changes nothing if they
differ.

## Install

Needs root and LSPosed.

1. Install the APK from [Releases](https://github.com/proshiv85-byte/OriginGenie/releases).
2. Enable it in LSPosed with the scope `com.bbk.launcher2`.
3. Restart the launcher: `su -c 'am force-stop com.bbk.launcher2'`, or reboot.

If nothing changes, look in LSPosed's log for `GenieOriginOS: Installed 17 hooks`, then
`Genie finished: frames=…` after each app open or close. OriginOS often mutes app logs in logcat.

To undo it, disable the module and restart the launcher.

Small windows can fold into the bubble at the side of the screen in the same way. This is off by default, as
that animation belongs to System UI: turn on either direction in the settings, where each has its own speed,
bend and stretch, add `com.android.systemui` to the scope, and reboot. After any error there the module leaves
System UI's own animation alone until the next restart.

## Tuning

Open **OriginGenie** from the home screen, or the module's settings in LSPosed. The preview runs
the same motion and shape code as the launcher, on a picture of this phone's own home screen; tap an
icon to see the animation from there. While Bend, Stretch or Rounded corners is dragged the window
stays halfway to show its shape. Changes apply to the next animation, without a restart. 100 % is the
animation as measured.

The picture comes from the launcher (`HomePicture`): a small copy of its window, made when the home
screen has been still for 1.5 s after an app closed, at most every 30 s. It stays in the launcher's
memory until the settings screen asks for it, and is then kept in that app's private files
(`HomeStore`). Until there is one, the preview shows a plain page of common apps.

| Setting | Range | |
| --- | --- | --- |
| Speed | 50–150 % | the springs SurfaceFlinger runs are scaled, so the launcher keeps step |
| Bend | 0–150 % | how much the window narrows towards the icon |
| Stretch | 0–150 % | how far its two ends come apart; it goes along with the bend |
| Height after a flick | 0–200 % | how high a window flies when it is swiped away |
| Rounded corners | 0–200 % | |

The app stores them through LSPosed's shared preferences and needs no root. `persist.genie.enabled` set
to 0 still turns everything off. `persist.genie.open`, `.close` and `.funnel` only count until the
settings screen has been opened once.

## How it works

OriginOS animates windows inside SurfaceFlinger, which can only move and crop them as rectangles. So
SurfaceFlinger moves a hidden stand-in, and the launcher draws the app's captured pixels in its place.

- `WindowMotion` recomputes vivo's springs to follow the stock timing. It runs on the display's clock and
  is only nudged towards SurfaceFlinger's progress, which arrives in steps. After a swipe the window's
  vertical path is a spring of its own, fitted to recordings. Tests compare it with recorded rectangles.
- `Sheet` is the shape: every row of the page moves on its own between the icon's column and the full
  width. The tables in `Curves` were fitted to outlines measured in recordings; no OriginRE code is
  used. `SheetTest` compares them with the measurements.
- The shape depends on how far the window has come since it was let go, not on its size.
- `FramePool` books every frame for a refresh of its own, one later than usual, so none is dropped.
  A buffer SurfaceFlinger returns without a fence rests for 40 ms before it is drawn again: with two
  windows on screen the panel may still be reading it. That flashed on the panel but not in recordings.
- When an animation is interrupted, `GenieSession` keeps its picture and shape until the next one takes
  over. An app reopened mid-close goes on from there, still bent towards its icon.
- The icon is drawn into the bent window, and the launcher's own flying copy is held back meanwhile.
- An app can be used while it still opens. Android gives touches only to a window that is at least half
  opaque and has nothing of another app on top. So from 85 % of the way on, the real window is right behind
  its picture, which is a trusted overlay; the launcher has the permission for that. Until then, touches on
  the opening window are dropped, so they can't start an icon below it.
- A picture of an app can't keep up with a finger. The last few pixels of bend therefore go between 95 and
  98.5 % of the way, and from there on the real window is shown in its place, so scrolling is smooth.
- Widgets, split screen, landscape, floating windows that open from an icon and secure apps keep the stock animation.

## Build and test

    ./gradlew :app:testDebugUnitTest :app:assembleRelease

The APK is signed with the debug key of the computer that builds it, so uninstall a released version
before installing your own build.

`app/src/debug/…/Harness.kt` runs the module against a real SurfaceFlinger on a rooted emulator, using
the launcher's own classes from its APK. The command is in the file.

## License

GPL-3.0 (see `COPYING`), as a derivative of OFlow by Kostubet. OFlow credits its transition code to
CherryPick Icons by immorgue and its row-spring model to ba31k's GenieEngine; `Spring.kt` comes from there.
