package com.sweak.qralarm.eink.shizuku;

// Runs inside a Shizuku "user service" process with shell (adb) privileges.
interface IShellService {
    // Called by the Shizuku server when the service is unbound with remove = true.
    void destroy() = 16777114;

    // Runs `sh -c command` and returns "exitCode\n" followed by stdout and stderr.
    String exec(String command) = 1;
}
