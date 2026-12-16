package app.kemofure.translator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class SceneTranslator {
    static final int PORT = 18765;

    private SceneTranslator() {}

    static String translate(GameText gameText, GameText.Reading reading, List<String> preceding,
            int port, String token, int readTimeout) throws Exception {
        StringBuilder prompt = new StringBuilder("〖背景信息〗\n")
                .append(switch (reading.scene()) {
                    case BATTLE_GUIDE -> "日版手游《动物朋友3》的战斗教学。请准确保留玩法提示和数值。\n";
                    case STORY -> "日版手游《动物朋友3》的剧情对话。动物朋友们在加帕里公园一起探险。\n";
                    case INTERFACE -> "日版手游《动物朋友3》的界面或操作说明。请保留数值和操作对象。\n";
                });
        String hints = gameText.hintsFor(reading, preceding);
        if (!hints.isEmpty()) {
            prompt.append("请使用这些固定译名：").append(hints).append("。\n");
        }
        if (!reading.speaker().isEmpty()) {
            prompt.append("说话角色：").append(gameText.name(reading.speaker())).append("。\n");
        }
        if (!preceding.isEmpty()) {
            prompt.append("前文（仅供理解）：「").append(String.join("」「", preceding)).append("」\n");
        }
        prompt.append("请结合背景将下方日文译成自然、简短的简体中文游戏字幕。")
                .append("按原句语气，少用书面语。只输出这一句译文，不要附角色名、前文或解释。\n")
                .append("〖待翻译文本〗\n").append(reading.source());

        JSONObject message = new JSONObject().put("role", "user").put("content", prompt.toString());
        JSONObject request = new JSONObject()
                .put("model", "kemofure-dialogue")
                .put("messages", new JSONArray().put(message))
                .put("max_tokens", Math.min(160, Math.max(36, reading.source().length() * 2)))
                .put("temperature", 0.15)
                .put("seed", 42);
        byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(
                "http://127.0.0.1:" + port + "/v1/chat/completions").openConnection();
        try {
            connection.setConnectTimeout(800);
            connection.setReadTimeout(readTimeout);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            if (token != null) {
                connection.setRequestProperty("Authorization", "Bearer " + token);
            }
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            try (InputStream input = connection.getInputStream()) {
                String json = new String(input.readNBytes(64 * 1024), StandardCharsets.UTF_8);
                JSONObject choice = new JSONObject(json).getJSONArray("choices").getJSONObject(0);
                String result = choice.getJSONObject("message").getString("content").strip();
                if (result.isBlank() || result.length() > Math.max(60, reading.source().length() * 3)
                        || "length".equals(choice.optString("finish_reason"))) {
                    throw new IOException("The translation response was incomplete or too long");
                }
                return result;
            }
        } finally {
            connection.disconnect();
        }
    }
}
