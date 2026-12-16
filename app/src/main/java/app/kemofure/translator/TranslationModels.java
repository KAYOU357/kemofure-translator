package app.kemofure.translator;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

final class TranslationModels {
    private static final String JAPANESE = TranslateLanguage.JAPANESE;
    private static final String CHINESE = TranslateLanguage.CHINESE;
    private static Task<Void> download;

    private TranslationModels() {}

    static Translator createTranslator() {
        return Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(JAPANESE)
                .setTargetLanguage(CHINESE)
                .build());
    }

    static Task<Boolean> isReady() {
        RemoteModelManager models = RemoteModelManager.getInstance();
        Task<Boolean> japanese = models.isModelDownloaded(
                new TranslateRemoteModel.Builder(JAPANESE).build());
        Task<Boolean> chinese = models.isModelDownloaded(
                new TranslateRemoteModel.Builder(CHINESE).build());
        return Tasks.whenAll(japanese, chinese)
                .onSuccessTask(ignored -> Tasks.forResult(japanese.getResult() && chinese.getResult()));
    }

    static Task<Void> pendingDownload() {
        return download != null && !download.isComplete() ? download : null;
    }

    static Task<Void> download() {
        Task<Void> pending = pendingDownload();
        if (pending != null) {
            return pending;
        }
        Translator translator = createTranslator();
        download = translator.downloadModelIfNeeded(new DownloadConditions.Builder().build());
        download.addOnCompleteListener(result -> translator.close());
        return download;
    }
}
