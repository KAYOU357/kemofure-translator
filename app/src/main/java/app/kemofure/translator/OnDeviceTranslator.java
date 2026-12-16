package app.kemofure.translator;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;

final class OnDeviceTranslator {
    private record Server(Process process, int port, String token) {}

    private static final String LOOPBACK = "127.0.0.1";
    private final Context context;
    private volatile boolean closed;
    private Server server;

    OnDeviceTranslator(Context context) {
        this.context = context.getApplicationContext();
    }

    String translate(GameText gameText, GameText.Reading reading, List<String> preceding) throws Exception {
        Server local = startIfNeeded();
        try {
            awaitReady(local);
            return SceneTranslator.translate(gameText, reading, preceding, local.port(), local.token(), 15000);
        } catch (Exception error) {
            release(local);
            throw error;
        }
    }

    synchronized void close() {
        closed = true;
        if (server != null) {
            release(server);
        }
    }

    private synchronized Server startIfNeeded() throws IOException {
        if (closed) {
            throw new IOException("On-device translation is stopped");
        }
        if (server != null && server.process().isAlive()) {
            return server;
        }
        if (!OfflineModel.isInstalled(context)) {
            throw new IOException("The on-device model is unavailable");
        }
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))) {
            port = socket.getLocalPort();
        }
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        File executable = OfflineModel.executable(context);
        ProcessBuilder builder = new ProcessBuilder(executable.getAbsolutePath(), "-m",
                OfflineModel.modelFile(context).getAbsolutePath(), "--alias", "kemofure-dialogue",
                "--host", LOOPBACK, "--port", Integer.toString(port), "--api-key", token,
                "--ctx-size", "1024", "--parallel", "1", "--batch-size", "192", "--ubatch-size", "192",
                "--threads", "4", "--threads-batch", "4", "--n-gpu-layers", "0",
                "--no-webui", "--log-disable");
        builder.environment().put("LD_LIBRARY_PATH", executable.getParent());
        builder.directory(context.getFilesDir());
        builder.redirectErrorStream(true).redirectOutput(new File("/dev/null"));
        server = new Server(builder.start(), port, token);
        return server;
    }

    private void awaitReady(Server local) throws Exception {
        long until = SystemClock.elapsedRealtime() + 22000;
        do {
            if (closed || !local.process().isAlive()) {
                throw new IOException("On-device model process exited");
            }
            HttpURLConnection health = (HttpURLConnection) new URL(
                    "http://" + LOOPBACK + ":" + local.port() + "/health").openConnection();
            try {
                health.setConnectTimeout(450);
                health.setReadTimeout(450);
                health.setInstanceFollowRedirects(false);
                if (health.getResponseCode() == HttpURLConnection.HTTP_OK) {
                    return;
                }
            } catch (IOException waiting) {
                // The server may still be opening its listening socket.
            } finally {
                health.disconnect();
            }
            Thread.sleep(220);
        } while (SystemClock.elapsedRealtime() < until);
        throw new IOException("On-device model startup timed out");
    }

    private synchronized void release(Server local) {
        local.process().destroy();
        if (local == server) {
            server = null;
        }
    }
}
