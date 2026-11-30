package com.wrakeeb.runningservices;

interface IDeviceShell {
    String[] snapshot(int user);
    boolean forceStop(int user, String pkg);
    String backgroundPolicy(int user, String pkg);
    String setBackgroundRestricted(int user, String pkg, boolean restricted);
    boolean setAppDisabled(int user, String pkg, boolean disabled);
    String setBackgroundMode(int user, String pkg, String mode);
    void setEnabledMode(int user, String pkg, int mode);
}
