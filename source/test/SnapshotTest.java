package com.wrakeeb.runningservices;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class SnapshotTest {
    public static void main(String[] args) {
        String processes = "  *APP* UID 10233 ProcessRecord{a 155:app.sample:worker/u0a233}\n"
                + "    packageList={app.sample, app.shared}\n"
                + "  *APP* UID 99910233 ProcessRecord{b 156:app.sample/u999a233}\n"
                + "    packageList={app.sample}\n"
                + "  *APP* UID 10233 ProcessRecord{c 0:app.sample/u0a233}\n"
                + "    packageList={app.sample}\n";
        String services = "  * ServiceRecord{a u0 app.sample/.Worker c:app.sample}\n"
                + "    app=ProcessRecord{a 155:app.sample:worker/u0a233}\n"
                + "  * ServiceRecord{b u0 app.sample/.Waiting}\n"
                + "    app=null\n"
                + "  * ServiceRecord{stale u0 app.sample/.Stale}\n"
                + "    app=ProcessRecord{stale 999:app.sample/u0a233}\n"
                + "  * ServiceRecord{c u999 app.sample/.Cloned}\n"
                + "    app=ProcessRecord{b 156:app.sample/u999a233}\n";
        Set<String> actual = new HashSet<>(Arrays.asList(DeviceShell.parseSnapshot(0, processes, services)));
        Set<String> expected = Set.of("app.sample\tP\t155\tapp.sample:worker",
                "app.shared\tP\t155\tapp.sample:worker", "app.sample\tS\t155\t.Worker");
        assert actual.equals(expected) : actual;
        assert DeviceShell.parseBackgroundMode("No operations.\nDefault mode: allow").equals("allow");
        assert DeviceShell.parseBackgroundMode("RUN_ANY_IN_BACKGROUND: ignore; time=+1s").equals("ignore");
        assert DeviceShell.parseBackgroundMode("Unknown package").equals("unknown");
        System.out.println("Snapshot parser check passed.");
    }
}
