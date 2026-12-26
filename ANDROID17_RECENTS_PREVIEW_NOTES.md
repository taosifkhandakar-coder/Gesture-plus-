# Android 17 native Recent Apps preview update

Target: Redmi Turbo 3 / HyperOS 4 / Android 17.

Changes in this source update:
- Keeps preview capture native-only; no MediaProjection, Accessibility screenshot, or placeholder preview is added.
- Captures the currently foregrounded task BEFORE launching NavGesture's Recents host activity. Android 17's `takeTaskSnapshot(taskId, updateCache=false)` requires the task to remain visible, so requesting it after the host is launched can return null.
- For older background tasks, tries the native WindowManager Recents snapshot API and then ActivityTaskManager's cached native TaskSnapshot.
- Uses `takeTaskSnapshot(updateCache=false)` first for a visible task and does not fall back to `updateCache=true`, which may return an app-theme snapshot rather than real app content.
- Records whether foreground pre-capture succeeded or failed, including the task ID, package, and diagnostic reason.
- Continues to report `READ_FRAME_BUFFER` permission failures and does not attempt to bypass OS/HyperOS restrictions.
- Retains the horizontal One UI Tilt Stack UI and the existing task controls.

Important limitations:
- All native snapshot routes remain subject to OS permissions, secure-window policy, and device firmware behaviour.
- If an app explicitly finishes/removes its task before NavGesture gets a chance to capture it, Android may remove or omit the task snapshot. The app cannot reconstruct a native preview after the task and its snapshot have been removed.
- A task that is still in Recents but has no Android-provided snapshot will remain blank rather than showing a fabricated or ordinary screenshot.

This update improves capture timing and API ordering; it does not bypass Android or HyperOS security restrictions. APK compilation and testing on the physical Redmi Turbo 3 are still required.
