package com.vijayyaso.navgesture.shizuku;

interface IShellUserService {
    void destroy() = 16777114;
    String exec(in String[] args) = 1;
    String launchFloating(String component, String packageName, int left, int top, int right, int bottom) = 2;
    String resizeFloating(String packageName, int left, int top, int right, int bottom) = 3;
    String startNativeSmallFreeform() = 4;
    String floatAppNative(String component, String packageName, boolean alreadyForeground) = 5;
    String getActiveRecentTasksJson() = 6;
    android.os.Bundle getTaskSnapshotBundle(int taskId, boolean highRes) = 7;
    boolean removeAndStopTask(int taskId, String packageName, boolean forceStopPkg) = 8;
    boolean clearAllRecentTasks(in String[] packagesToStop) = 9;
    boolean focusTask(int taskId) = 10;
    String getTopResumedJson() = 11;
}
