package edu.hitsz.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 定期检查本机模拟器，通过 ADB 恢复联机端口转发。 */
final class EmulatorPortForwarder implements Runnable {
    private static final int CHECK_INTERVAL_MS = 2000;

    private final String adb;
    private final String tcpPort;

    EmulatorPortForwarder(int port) throws IOException {
        adb = locateAdb().toString();
        tcpPort = "tcp:" + port;
    }

    /** 定时检查在线模拟器，冷启动后缺少规则时重新设置。 */
    @Override
    public void run() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
//              // 找到不同的模拟器
                for (String line : runAdb(adb, "devices").split("\\R")) {
                    String[] fields = line.trim().split("\\s+");
                    if (fields.length >= 2 && fields[0].startsWith("emulator-")
                            && "device".equals(fields[1])) {
                        updateEmulator(adb, fields[0], tcpPort);
                    }
                }
            } catch (IOException e) {
                System.err.println("Could not list emulators: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            try {
                Thread.sleep(CHECK_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 只补当前对战端口的缺失规则，保留已有设备转发。 */
    private static void updateEmulator(String adb, String serial, String tcpPort)
            throws InterruptedException {
        try {
            String rules = runAdb(adb, "-s", serial, "reverse", "--list");
            for (String line : rules.split("\\R")) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length >= 2 && tcpPort.equals(fields[fields.length - 2])) {
                    return;
                }
            }
            runAdb(adb, "-s", serial, "reverse", "--no-rebind", tcpPort, tcpPort);
            System.out.println("ADB reverse ready: " + serial + " " + tcpPort);
        } catch (IOException e) {
            // 冷启动期间设备可能还没准备好，下一轮继续检查。
            System.err.println("ADB reverse pending for " + serial + ": " + e.getMessage());
        }
    }

    /** 通过环境变量或 Windows 默认 SDK 位置定位 platform-tools 中的 adb。 */
    private static Path locateAdb() throws IOException {
        String adbName = System.getProperty("os.name").startsWith("Windows") ? "adb.exe" : "adb";
        for (String variable : List.of("ANDROID_HOME", "ANDROID_SDK_ROOT", "LOCALAPPDATA")) {
            String value = System.getenv(variable);
            if (value == null || value.isBlank()) {
                continue;
            }
            Path sdk = Path.of(value);
            if ("LOCALAPPDATA".equals(variable)) {
                sdk = sdk.resolve("Android").resolve("Sdk");
            }
            Path adb = sdk.resolve("platform-tools").resolve(adbName);
            if (Files.isRegularFile(adb)) {
                return adb;
            }
        }
        throw new IOException("ADB not found. Set ANDROID_HOME to the Android SDK directory.");
    }

    /** 调用本机 SDK 的 adb，限制等待时间，避免某台设备卡住整个检查。 */
    private static String runAdb(String adb, String... args)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(adb);
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                throw new IOException("ADB command timed out");
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new IOException(output.trim());
            }
            return output;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

}
