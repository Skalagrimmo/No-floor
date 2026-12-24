# No Floor Plan

Offline Android 3D stealth game prototype: procedural voxel structures, guards, gadgets, terminals and a custom OpenGL renderer. This recovery stage restores the build/test baseline without changing gameplay.

## Build and test

- JDK 21
- Android SDK (compile SDK 36.1; min SDK 24 / Android 7.0)
- Gradle 9.3.1, supplied by the checked-in wrapper

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

On Windows use `gradlew.bat`. The APK is generated under `app/build/outputs/apk/debug/`. GitHub Actions uploads the debug APK and separate diagnostics. No Firebase project, Gemini key, or other API credentials are needed.

If a local AI Studio `debug.keystore` exists at the repository root, the debug build keeps using it. Otherwise Gradle uses its standard local debug key. CI-generated keys may differ across builds, so Android may reject an in-place update signed with a different key. Do not uninstall an existing installation without backing up its data.

Release signing retains the existing environment-based configuration (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`).

## Existing tests

The current source tree contains 50 JVM test methods spanning:
- thermal monitoring, FPS governor and frame budget;
- geometry batching, culling, shader/VAO/VBO/shadow systems;
- guard AI, vector math and voxel generation;
- basic Android/Robolectric checks.

CI verifies compilation and JVM tests. These are not a substitute for an actual GPU/device test.

## Device smoke test

1. Install the debug APK on Android 7.0+; launch and confirm a level is visible.
2. Test movement, camera, interaction, and navigation. Check that no UI control is cut off.
3. Tap the FPS/temperature badge to open the existing telemetry dialog.
4. Record actual FPS, target FPS, frame time, battery temperature, thermal tier, draw calls, culling/batching counters, texture detail, and shadow/post-processing status at idle and after normal gameplay.
5. Compare Balanced and Battery Saver profiles at normal device temperature. Do not deliberately heat a device.
6. Note renderer/GLES capability, Android version and device name. Check background/resume and relaunch.

Battery temperature is a reported Android battery sensor value, not a direct GPU/SoC junction temperature. The engine's thermal policy and optional rendering passes are to be validated on-device before reuse in other projects.
