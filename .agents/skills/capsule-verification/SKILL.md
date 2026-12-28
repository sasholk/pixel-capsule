---
name: capsule-verification
description: Verify an Android overlay change, reproduce failures on an isolated emulator and collect evidence before distributing Pixel Capsule.
---
Run from the repository root with JDK 17 and Android SDK 35.

- Run git diff --check and ./gradlew checkState :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug. Inspect lint output and any newly introduced warnings.
- Use a clean disposable portrait API 35+ AVD, standard animator scale and a single adb target. Run bash scripts/emulator-smoke.sh. Never grant services on a personal device. The fixture uses its own silent MediaSession in a debug build.
- Inspect app/build/reports/smoke/result.txt, events.txt and every numbered PNG. Confirm the system panel itself is visible, the header is clear, and the resumed window is compact. Check opening-draws-ns.txt. Investigate missing evidence or inconsistent dimensions before approving.
- Reproduce any failure with the same revision, API and trigger. Preserve the first failing report outside the next run, reduce the trace, add a regression, fix and repeat. Do not hide flakes behind retries.
- After a push, check the run for that exact SHA. If cloud execution fails, inspect job logs and artifacts and run the affected commands locally where possible. Confirm the installable APK version and signing certificate against the previous build. Record what ran and what remains unknown.
