package io.glasspod;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Runs shell commands through Magisk su (granted to Pod once from adb). */
final class Root {
    private Root() {}

    static String run(String cmd) { return run(cmd, false); }

    /** global = run in the system's mount namespace (Magisk --mount-master), needed to see other apps' /data/data. */
    static String run(String cmd, boolean global) {
        try {
            Process p = (global ? new ProcessBuilder("su", "--mount-master", "-c", cmd) : new ProcessBuilder("su", "-c", cmd))
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String l; (l = r.readLine()) != null; ) sb.append(l).append('\n');
            }
            p.waitFor();
            return sb.toString().trim();
        } catch (Exception e) { return null; }
    }

    static void async(String cmd) { new Thread(() -> run(cmd)).start(); }
}
