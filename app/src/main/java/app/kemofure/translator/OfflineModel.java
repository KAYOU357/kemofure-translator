package app.kemofure.translator;

import android.content.Context;
import android.net.Uri;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

final class OfflineModel {
    static final long SIZE = 1_348_432_160L;
    private static final String SHA256 = "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942";
    private static final ExecutorService IMPORTER = Executors.newSingleThreadExecutor();
    private static Task<Void> importTask;

    private OfflineModel() {}

    static File modelFile(Context context) {
        return new File(context.getFilesDir(), "kemofure-offline.gguf");
    }

    static File executable(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libkemofure_llama_server.so");
    }

    static boolean isSupported(Context context) {
        return executable(context).canExecute();
    }

    static boolean isInstalled(Context context) {
        return isSupported(context) && modelFile(context).length() == SIZE;
    }

    static Task<Void> pendingImport() {
        return importTask != null && !importTask.isComplete() ? importTask : null;
    }

    static Task<Void> importModel(Context context, Uri source) {
        Task<Void> active = pendingImport();
        if (active != null) {
            return active;
        }
        Context application = context.getApplicationContext();
        importTask = Tasks.call(IMPORTER, () -> {
            copyAndVerify(application, source);
            return null;
        });
        return importTask;
    }

    private static void copyAndVerify(Context context, Uri source) throws Exception {
        File target = modelFile(context);
        File staged = File.createTempFile("offline-model-", ".staging", target.getParentFile());
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try {
            long copied = 0;
            try (InputStream input = context.getContentResolver().openInputStream(source);
                    OutputStream output = Files.newOutputStream(staged.toPath())) {
                if (input == null) {
                    throw new IOException("Cannot open model file");
                }
                byte[] buffer = new byte[256 * 1024];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    copied += length;
                    if (copied > SIZE) {
                        throw new IOException("Unexpected model file size");
                    }
                    digest.update(buffer, 0, length);
                    output.write(buffer, 0, length);
                }
            }
            if (copied != SIZE || !SHA256.equals(HexFormat.of().formatHex(digest.digest()))) {
                throw new IOException("The model is not the supported Hy-MT3 file");
            }
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged.toPath());
        }
    }
}
