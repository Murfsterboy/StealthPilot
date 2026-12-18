package com.stealthpilot;

// Runs inside Shizuku's shell process (see ShellService).
interface IShellService {
    // Transaction code Shizuku uses to stop a user service.
    void destroy() = 16777114;

    // Runs `sh -c cmd`. Returns "<exit code>\n<combined output>".
    String exec(String cmd) = 1;
}
