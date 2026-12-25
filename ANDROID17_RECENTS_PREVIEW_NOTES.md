# Android 17 native Recent Apps preview update

Target: Redmi Turbo 3 / HyperOS 4 / Android 17.

Changes in this source update:
- Keeps preview capture native-only; no MediaProjection, Accessibility screenshot, or placeholder preview is added.
- Stops swallowing `SecurityException` during reflective `getTaskSnapshot` / `takeTaskSnapshot` calls.
- Tries `WindowManager.snapshotTaskForRecents`, then cached `ActivityTaskManager.getTaskSnapshot`, then Android 17 `ActivityTaskManager.takeTaskSnapshot`.
- Stores the first native-preview failure in NavGesture's in-app Troubleshooting diagnostics so the exact failure stage/reason can be copied.
- Bumps app version to 1.4.1 (versionCode 14).

Important: all native snapshot routes remain subject to the OS `READ_FRAME_BUFFER` permission and task visibility/snapshot policy. This update improves compatibility and diagnostics; it does not bypass Android or HyperOS security restrictions.
