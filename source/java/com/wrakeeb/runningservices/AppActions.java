package com.wrakeeb.runningservices;

import android.content.SharedPreferences;
import android.content.pm.PackageManager;

final class AppActions {
    enum Change {
        STOP("Force stop"), LIMIT_STARTUP("Limit auto-start"), DISABLE("Disable"),
        ENABLE("Re-enable"), RESTRICT("Restrict background activity"),
        ALLOW("Allow background activity"), RESTORE("Restore previous settings");

        final String label;
        Change(String label) { this.label = label; }
    }

    static final class Result {
        final boolean success;
        final boolean stopIssued;
        final String message;
        Result(boolean success, boolean stopIssued, String message) {
            this.success = success;
            this.stopIssued = stopIssued;
            this.message = message;
        }
    }

    private final SharedPreferences history;
    private final PackageManager packages;
    private final int user;

    AppActions(SharedPreferences history, PackageManager packages, int user) {
        this.history = history;
        this.packages = packages;
        this.user = user;
    }

    Result apply(IDeviceShell device, String pkg, Change change) throws Exception {
        if (change == Change.STOP) {
            boolean stopped = device.forceStop(user, pkg);
            return new Result(stopped, true, stopped ? "Force-stopped" : "Android couldn’t confirm the stop");
        }

        String installation = pkg + ":" + packages.getPackageInfo(pkg, 0).firstInstallTime;
        String background = installation + ":background";
        String enabled = installation + ":enabled";

        if (change == Change.RESTORE) return restore(device, pkg, enabled, background);
        if (change == Change.DISABLE || change == Change.ENABLE) {
            boolean disable = change == Change.DISABLE;
            int prior = packages.getApplicationEnabledSetting(pkg);
            int next = disable ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
            if (prior == next) return result(true, disable ? "Already disabled" : "Already enabled");
            remember(enabled, Integer.toString(prior));
            return device.setAppDisabled(user, pkg, disable)
                    ? result(true, disable ? "App disabled" : "App re-enabled")
                    : result(false, "Android couldn’t confirm the app state");
        }

        boolean restrict = change != Change.ALLOW;
        String mode = device.backgroundPolicy(user, pkg);
        if ("unknown".equals(mode)) return result(false, "Android couldn’t read the previous background setting");
        if (restrict ? !isRestricted(mode) : !"allow".equals(mode)) {
            remember(background, mode);
            mode = device.setBackgroundRestricted(user, pkg, restrict);
        }
        if (restrict ? !isRestricted(mode) : !"allow".equals(mode)) {
            return result(false, "Android couldn’t confirm the background setting");
        }
        if (change != Change.LIMIT_STARTUP) {
            return result(true, restrict ? "Background activity restricted" : "Background activity allowed");
        }
        try {
            boolean stopped = device.forceStop(user, pkg);
            return new Result(stopped, true, stopped ? "Stopped · Background restricted" : "Background restricted · Stop unconfirmed");
        } catch (Exception e) {
            android.util.Log.w("RunningServices", "Stop after restricting background activity failed", e);
            return result(false, "Background restricted · Stop unconfirmed");
        }
    }

    private Result restore(IDeviceShell device, String pkg, String enabled, String background) {
        String enabledMode = history.getString(enabled, null);
        String backgroundMode = history.getString(background, null);
        if (enabledMode == null && backgroundMode == null) return result(false, "No previous settings saved");
        boolean complete = true;
        if (enabledMode != null) {
            try {
                int mode = Integer.parseInt(enabledMode);
                if (packages.getApplicationEnabledSetting(pkg) != mode) device.setEnabledMode(user, pkg, mode);
                complete = packages.getApplicationEnabledSetting(pkg) == mode && history.edit().remove(enabled).commit();
            } catch (Exception e) {
                complete = false;
                android.util.Log.w("RunningServices", "Could not restore enabled state", e);
            }
        }
        if (backgroundMode != null) {
            try {
                String current = device.backgroundPolicy(user, pkg);
                if (!sameMode(current, backgroundMode)) current = device.setBackgroundMode(user, pkg, backgroundMode);
                if (!sameMode(current, backgroundMode) || !history.edit().remove(background).commit()) complete = false;
            } catch (Exception e) {
                complete = false;
                android.util.Log.w("RunningServices", "Could not restore background setting", e);
            }
        }
        return complete ? result(true, "Previous settings restored")
                : result(false, "Some settings couldn’t be restored. You can retry.");
    }

    private static boolean sameMode(String current, String saved) {
        if ("errored".equals(current)) current = "deny";
        if ("errored".equals(saved)) saved = "deny";
        return saved.equals(current);
    }

    private void remember(String key, String value) {
        if (!history.contains(key) && !history.edit().putString(key, value).commit()) {
            throw new IllegalStateException("Could not save the original setting.");
        }
    }

    static boolean isRestricted(String value) {
        return "ignore".equals(value) || "deny".equals(value) || "errored".equals(value);
    }

    private static Result result(boolean success, String message) {
        return new Result(success, false, message);
    }
}
