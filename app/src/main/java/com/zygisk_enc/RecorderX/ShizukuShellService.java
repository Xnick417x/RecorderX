package com.zygisk_enc.RecorderX;

import android.content.Context;
import androidx.annotation.Keep;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class ShizukuShellService extends IShizukuShellService.Stub {
    private static final int MAX_OUTPUT_BYTES = 65536;

    @Keep
    public ShizukuShellService() {
    }

    @Keep
    public ShizukuShellService(Context context) {
    }

    @Override
    public void destroy() {
        System.exit(0);
    }

    @Override
    public String exec(String command) {
        if (command == null || command.trim().isEmpty()) return "";
        Process process = null;
        try {
            process = new ProcessBuilder("sh", "-c", command)
                    .redirectErrorStream(true)
                    .start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            try (InputStream is = process.getInputStream()) {
                int read;
                while ((read = is.read(buf)) != -1 && total < MAX_OUTPUT_BYTES) {
                    int toWrite = Math.min(read, MAX_OUTPUT_BYTES - total);
                    out.write(buf, 0, toWrite);
                    total += toWrite;
                }
            }
            process.waitFor(4, TimeUnit.SECONDS);
            return out.toString(StandardCharsets.UTF_8.name()).trim();
        } catch (Exception e) {
            return null;
        } finally {
            if (process != null) {
                try { process.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public String readFile(String path) {
        if (path == null || path.isEmpty()) return null;
        File file = new File(path);
        if (!file.exists() || !file.canRead()) return null;
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = fis.read(buf)) != -1 && total < MAX_OUTPUT_BYTES) {
                int toWrite = Math.min(read, MAX_OUTPUT_BYTES - total);
                out.write(buf, 0, toWrite);
                total += toWrite;
            }
            return out.toString(StandardCharsets.UTF_8.name()).trim();
        } catch (Exception e) {
            return null;
        }
    }
}
