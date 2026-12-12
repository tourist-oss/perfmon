package com.perfmon;

interface IProbeShell {
    /**
     * Runs inside a process that Shizuku started with shell identity, so privileged files such as
     * /proc/stat and the KGSL GPU counters are readable there without forking a shell each time.
     */
    String readProbe();

    /** Diagnostic dump of the KGSL sysfs directory, used when GPU counters come back empty. */
    String kgslInfo();

    /**
     * Adds this package to the doze whitelist and grants the background app-ops, using the shell
     * identity Shizuku already holds. Returns one line per command with its output.
     */
    String whitelistBattery();
}
