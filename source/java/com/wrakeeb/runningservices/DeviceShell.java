package com.wrakeeb.runningservices;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DeviceShell extends IDeviceShell.Stub {
    static final String PACKAGE = "com.wrakeeb.runningservices";
    static final String SHIZUKU = "moe.shizuku.privileged.api";
    private static final String BACKGROUND = "RUN_ANY_IN_BACKGROUND";
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern PROCESS = Pattern.compile("^\\s*\\*APP\\* UID (\\d+) ProcessRecord\\{\\S+ ([1-9]\\d*):([^/]+)/");
    private static final Pattern PACKAGES = Pattern.compile("^\\s*packageList=\\{([^}]+)\\}");
    private static final Pattern SERVICE = Pattern.compile("^\\s*\\* ServiceRecord\\{\\S+ u(\\d+) ([^/\\s]+)/([^\\s}]+)");
    private static final Pattern SERVICE_PROCESS = Pattern.compile("^\\s*app=ProcessRecord\\{\\S+ ([1-9]\\d*):");
    private static final Pattern MODE = Pattern.compile("(?m)^\\s*(?:RUN_ANY_IN_BACKGROUND|Default mode): (allow|ignore|deny|default|foreground|errored)\\b");

    // Shizuku uses this transaction to dispose of the user service.
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
            throws android.os.RemoteException {
        if (code == 16777115 && android.os.Binder.getCallingUid() == android.os.Process.myUid()) {
            System.exit(0);
        }
        return super.onTransact(code, data, reply, flags);
    }

    @Override public String[] snapshot(int user) {
        verifyCaller(user);
        return parseSnapshot(user,
                run("sh", "-c", "set -o pipefail; dumpsys -t 5 activity processes | sed -nE '/^[[:space:]]*(\\*APP\\*|packageList=)/p'"),
                run("sh", "-c", "set -o pipefail; dumpsys -t 5 activity services | sed -nE '/^[[:space:]]*(\\* ServiceRecord|app=ProcessRecord)/p'"));
    }

    static String[] parseSnapshot(int user, String processes, String services) {
        ArrayList<String> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> livePids = new HashSet<>();
        String processName = null;
        String pid = null;
        for (String line : processes.split("\n")) {
            Matcher header = PROCESS.matcher(line);
            if (line.trim().startsWith("*APP*")) {
                processName = null;
                if (header.find() && Long.parseLong(header.group(1)) / 100000 == user) {
                    pid = header.group(2);
                    livePids.add(pid);
                    processName = header.group(3);
                }
            } else if (processName != null) {
                Matcher list = PACKAGES.matcher(line);
                if (!list.find()) continue;
                for (String pkg : list.group(1).split(",\\s*")) {
                    if (seen.add(pkg + "/" + pid)) rows.add(pkg + "\tP\t" + pid + "\t" + processName);
                }
                processName = null;
            }
        }
        if (rows.isEmpty()) throw new IllegalStateException("Android returned no process data for this profile.");
        String pkg = null;
        String component = null;
        for (String line : services.split("\n")) {
            if (line.trim().startsWith("* ServiceRecord")) {
                Matcher header = SERVICE.matcher(line);
                pkg = null;
                if (header.find() && Integer.parseInt(header.group(1)) == user) {
                    pkg = header.group(2);
                    component = header.group(3);
                }
            } else if (pkg != null) {
                Matcher app = SERVICE_PROCESS.matcher(line);
                if (!app.find()) continue;
                if (!livePids.contains(app.group(1))) {
                    pkg = null;
                    continue;
                }
                if (seen.add(pkg + "/" + component)) rows.add(pkg + "\tS\t" + app.group(1) + "\t" + component);
                pkg = null;
            }
        }
        return rows.toArray(new String[0]);
    }

    @Override public boolean forceStop(int user, String pkg) {
        verifyMutable(user, pkg);
        run("am", "force-stop", "--user", Integer.toString(user), pkg);
        String state = run("dumpsys", "-t", "4", "package", pkg);
        return Pattern.compile("(?m)^\\s*User " + user + ":.*\\bstopped=true\\b").matcher(state).find();
    }

    @Override public String backgroundPolicy(int user, String pkg) {
        verifyCaller(user);
        verifyPackage(pkg);
        String result = run("cmd", "appops", "get", "--user", Integer.toString(user), pkg, BACKGROUND);
        return parseBackgroundMode(result);
    }

    static String parseBackgroundMode(String result) {
        Matcher matcher = MODE.matcher(result);
        return matcher.find() ? matcher.group(1) : "unknown";
    }

    @Override public String setBackgroundRestricted(int user, String pkg, boolean restricted) {
        return setBackgroundMode(user, pkg, restricted ? "ignore" : "allow");
    }

    @Override public String setBackgroundMode(int user, String pkg, String mode) {
        verifyMutable(user, pkg);
        if (!Set.of("allow", "ignore", "deny", "default", "foreground", "errored").contains(mode)) {
            throw new IllegalArgumentException("Invalid background policy.");
        }
        // The shell spells Android's MODE_ERRORED "deny".
        run("cmd", "appops", "set", "--user", Integer.toString(user), pkg, BACKGROUND,
                "errored".equals(mode) ? "deny" : mode);
        return backgroundPolicy(user, pkg);
    }

    @Override public boolean setAppDisabled(int user, String pkg, boolean disabled) {
        setEnabledMode(user, pkg, disabled ? 3 : 1);
        String profile = Integer.toString(user);
        boolean isDisabled = listed(run("pm", "list", "packages", "-3", "-d", "--user", profile, pkg), pkg);
        if (disabled && isDisabled) run("am", "force-stop", "--user", profile, pkg);
        return isDisabled == disabled;
    }

    @Override public void setEnabledMode(int user, String pkg, int mode) {
        verifyMutable(user, pkg);
        String command;
        switch (mode) {
            case 0: command = "default-state"; break;
            case 1: command = "enable"; break;
            case 2: command = "disable"; break;
            case 3: command = "disable-user"; break;
            case 4: command = "disable-until-used"; break;
            default: throw new IllegalArgumentException("Invalid enabled state.");
        }
        String profile = Integer.toString(user);
        if (mode >= 2) {
            String home = run("cmd", "package", "resolve-activity", "--brief", "--user", profile,
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME");
            String keyboard = run("settings", "--user", profile, "get", "secure", "default_input_method");
            String accessibility = run("settings", "--user", profile, "get", "secure", "enabled_accessibility_services");
            if (Arrays.stream(home.split("\n")).anyMatch(line -> line.startsWith(pkg + "/"))
                    || keyboard.startsWith(pkg + "/")
                    || Arrays.stream(accessibility.trim().split(":")).anyMatch(service -> service.startsWith(pkg + "/"))) {
                throw new SecurityException("Android is using this app for the home screen, keyboard or accessibility.");
            }
        }
        run("pm", command, "--user", profile, pkg);
    }

    private static boolean listed(String output, String pkg) {
        return Arrays.asList(output.split("\n")).contains("package:" + pkg);
    }

    private static void verifyCaller(int user) {
        if (user < 0 || android.os.Binder.getCallingUid() / 100000 != user) {
            throw new SecurityException("This Android profile cannot be managed.");
        }
    }

    private static void verifyPackage(String pkg) {
        if (pkg == null || !PACKAGE_NAME.matcher(pkg).matches()) throw new IllegalArgumentException("Invalid package.");
    }

    private static void verifyMutable(int user, String pkg) {
        verifyCaller(user);
        verifyPackage(pkg);
        String installed = run("pm", "list", "packages", "-3", "--user", Integer.toString(user), pkg);
        if (PACKAGE.equals(pkg) || SHIZUKU.equals(pkg) || !listed(installed, pkg)) {
            throw new SecurityException("Only installed third-party apps can be changed.");
        }
    }

    private static String run(String... command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final Process child = process;
            StringBuilder output = new StringBuilder();
            java.util.concurrent.FutureTask<String> reader = new java.util.concurrent.FutureTask<>(() -> {
                try (BufferedReader input = new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                    String line;
                    while ((line = input.readLine()) != null) {
                        if (output.length() + line.length() > 16_000_000) throw new IOException("Android output exceeded the limit.");
                        output.append(line).append('\n');
                    }
                }
                return output.toString();
            });
            new Thread(reader, "android-output").start();
            if (!child.waitFor(8, TimeUnit.SECONDS)) throw new IOException("Android did not respond in time.");
            String result = reader.get(2, TimeUnit.SECONDS);
            if (child.exitValue() != 0 || result.startsWith("Error:") || result.startsWith("Exception")) {
                throw new IOException("Android rejected " + command[0] + ".");
            }
            return result;
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException(e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Request interrupted.", e);
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }
}
