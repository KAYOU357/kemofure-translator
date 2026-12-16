package app.kemofure.translator;

import android.content.Context;
import android.graphics.Rect;

import com.google.mlkit.vision.text.Text;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;

final class GameText {
    enum Scene { INTERFACE, STORY, BATTLE_GUIDE }

    record Reading(Rect bounds, String source, int lines, Scene scene, String speaker) {
        boolean dialogue() {
            return scene != Scene.INTERFACE;
        }

        String key() {
            return scene + ":" + speaker + ":" + comparisonKey(source);
        }
    }

    private static final Pattern SPACING = Pattern.compile("\\s+");
    private static final Pattern EQUIVALENT = Pattern.compile("[\\p{Z}\\p{P}\\s]");
    private static final Pattern RAW_WAVE_COUNTER = Pattern.compile("(?i)WAVE\\s*(\\d+)\\s*/\\s*(\\d+)\\s*ターン\\s*(\\d+)");
    private static final Pattern MIRACLE_READY = Pattern.compile(
            "MPが(?:たまる|貯まる|溜まる)と(?:必殺技)?(?:けもの|ケモノ)ミラクルが(?:(?:発動|使用)できる|使える)(?:ように)?なります");
    private static final Pattern NAME_PLATE_NOISE = Pattern.compile("^[A-Za-z0-9]{1,2}[\\s:·・]*");
    private record Term(String japanese, String chinese, String comparison) {}

    private final Map<String, String> names;
    private final Map<String, String> vocabulary;
    private final List<Term> terminology;

    GameText(Context context) {
        Map<String, String> characters = new HashMap<>();
        Map<String, String> gameTerms = new HashMap<>();
        List<Term> all = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getResources().openRawResource(R.raw.japari_glossary), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] columns = line.split("\\t", 4);
                if (columns.length != 4) {
                    throw new IOException("Malformed glossary row");
                }
                String key = comparisonKey(columns[1]);
                Map<String, String> destination = switch (columns[0]) {
                    case "name" -> characters;
                    case "term" -> gameTerms;
                    default -> throw new IOException("Unknown glossary category");
                };
                if (destination.putIfAbsent(key, columns[2]) != null) {
                    throw new IOException("Duplicate glossary entry: " + key);
                }
                all.add(new Term(columns[1], columns[2], key));
            }
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot load the game glossary", error);
        }
        all.sort(Comparator.comparingInt((Term term) -> term.comparison().length()).reversed());
        names = Map.copyOf(characters);
        vocabulary = Map.copyOf(gameTerms);
        terminology = List.copyOf(all);
    }

    List<Reading> read(Text text, int width, int height, int cropTop) {
        List<Reading> readings = new ArrayList<>();
        for (Text.TextBlock block : text.getTextBlocks()) {
            Rect paragraph = new Rect();
            StringBuilder sentence = new StringBuilder();
            int lineCount = 0;
            for (Text.Line line : block.getLines()) {
                Rect bounds = line.getBoundingBox();
                String source = normalize(line.getText());
                if (bounds == null || bounds.isEmpty() || source.isEmpty()) {
                    continue;
                }
                Rect position = new Rect(bounds);
                position.offset(0, cropTop);
                boolean namePlate = isPossibleNamePlate(position, width, height);
                if (namePlate) {
                    source = cleanNamePlate(source);
                }
                if (name(source) != null || (namePlate && source.codePoints().anyMatch(GameText::isJapaneseScript))) {
                    readings.add(new Reading(position, source, 1, Scene.INTERFACE, ""));
                    continue;
                }
                paragraph.union(position);
                sentence.append(source);
                lineCount++;
            }
            if (!paragraph.isEmpty() && sentence.codePoints().anyMatch(GameText::isJapaneseScript)) {
                readings.add(new Reading(paragraph, sentence.toString(), lineCount, Scene.INTERFACE, ""));
            }
        }
        readings.sort(Comparator.comparingInt((Reading reading) -> reading.bounds().top)
                .thenComparingInt(reading -> reading.bounds().left));
        if (width > height) {
            boolean hasBattleGuide = readings.stream().anyMatch(reading ->
                    reading.bounds().top < height * 0.43
                            && (reading.source().contains("タッチして次へ")
                                    || reading.source().contains("ミラクルポイント")));
            if (hasBattleGuide) {
                groupDialogue(readings, width, height, Scene.BATTLE_GUIDE, 0.13, 0.31);
            } else {
                groupDialogue(readings, width, height, Scene.STORY, 0.74, 0.96);
            }
        }
        return readings.subList(0, Math.min(22, readings.size()));
    }

    private static boolean isPossibleNamePlate(Rect bounds, int width, int height) {
        return width > height && bounds.left >= width * 0.26 && bounds.left <= width * 0.52
                && bounds.top >= height * 0.65 && bounds.bottom <= height * 0.75
                && bounds.width() < width * 0.19;
    }

    private String cleanNamePlate(String source) {
        String withoutIcon = NAME_PLATE_NOISE.matcher(source).replaceFirst("");
        if (name(withoutIcon) != null) {
            return withoutIcon;
        }
        if (source.matches("(?i)(?:[A-Za-z0-9]\\s+)?Mirai")) {
            return "ミライ";
        }
        if (source.matches("(?i)(?:[A-Za-z0-9]\\s+)?Serval")) {
            return "サーバル";
        }
        return source;
    }

    private void groupDialogue(List<Reading> readings, int width, int height, Scene scene,
            double top, double bottom) {
        List<Reading> dialogue = new ArrayList<>();
        Reading speaker = null;
        for (Reading candidate : readings) {
            Rect box = candidate.bounds();
            if (box.left < width * 0.23 || box.left > width * 0.54) {
                continue;
            }
            if (scene == Scene.STORY && box.top >= height * 0.60 && box.top < height * 0.77
                    && name(candidate.source()) != null) {
                speaker = candidate;
            }
            if (box.top >= height * top && box.bottom <= height * bottom
                    && box.height() / candidate.lines() >= height * 0.025
                    && comparisonKey(candidate.source()).length() >= 3
                    && fixed(candidate.source()) == null) {
                if (!dialogue.isEmpty()) {
                    Rect previous = dialogue.get(dialogue.size() - 1).bounds();
                    if (Math.abs(previous.left - box.left) > width * 0.028
                            || box.top - previous.bottom > height * 0.043
                            || box.top < previous.top + height * 0.016) {
                        continue;
                    }
                }
                dialogue.add(candidate);
            }
        }
        if (dialogue.isEmpty()) {
            return;
        }
        Rect region = new Rect();
        StringBuilder source = new StringBuilder();
        int lines = 0;
        for (Reading part : dialogue) {
            region.union(part.bounds());
            source.append(part.source());
            lines += part.lines();
        }
        String who = speaker == null || Math.abs(speaker.bounds().left - region.left) > width * 0.07
                ? "" : speaker.source();
        readings.removeAll(dialogue);
        readings.add(0, new Reading(region, source.toString(), lines, scene, who));
    }

    String fixed(String source) {
        var counter = RAW_WAVE_COUNTER.matcher(source);
        if (counter.matches()) {
            return "第 " + counter.group(1) + "/" + counter.group(2) + " 波 · 第 " + counter.group(3) + " 回合";
        }
        String canonical = comparisonKey(source);
        if (MIRACLE_READY.matcher(canonical).matches()) {
            return "攒够 MP 后，就能发动必杀技「动物奇迹」。";
        }
        if (canonical.matches("(?:私たちは)?ミラクルポイントをMPと呼んでいます")) {
            return "我们把奇迹点数简称为 MP。";
        }
        String person = names.get(canonical);
        if (person != null) {
            return person;
        }
        return vocabulary.get(canonical);
    }

    String name(String source) {
        return names.get(comparisonKey(source));
    }

    static String comparisonKey(String source) {
        return EQUIVALENT.matcher(normalize(source)).replaceAll("");
    }

    private static String normalize(String source) {
        return SPACING.matcher(Normalizer.normalize(source, Normalizer.Form.NFKC).strip())
                .replaceAll(" ");
    }

    static String offlineSource(String source) {
        return source.replace("よぉし", "よし").replace("よーし", "よし")
                .replace("いくよー", "行くよ").replace("行くよー", "行くよ");
    }

    static String repair(String source, String translated) {
        if (source.contains("サーバル")) {
            translated = translated.replace("服务器", "薮猫").replace("萨巴鲁", "薮猫")
                    .replaceAll("(?i)\\b(?:Serval|Sabaru)\\b", "薮猫");
        }
        if (source.contains("ミライ")) {
            translated = translated.replace("米莱", "未来").replaceAll("(?i)\\bMirai\\b", "未来");
        }
        if (source.contains("ドール")) {
            translated = translated.replace("道尔", "豺狗").replace("多尔", "豺狗");
        }
        if (source.contains("フェネック")) {
            translated = translated.replace("费内克", "耳廓狐");
        }
        if (source.contains("ミラクルポイント")) {
            translated = translated.replaceAll("奇迹(?:分数|要点|点(?!数))", "奇迹点数");
        }
        if (source.contains("必殺技")) {
            translated = translated.replace("特殊的移动", "必杀技").replace("特殊移动", "必杀技")
                    .replace("特殊动作", "必杀技");
        }
        if (source.contains("けものミラクル") || source.contains("ケモノミラクル")) {
            translated = translated.replaceAll("(?i)Ke[a-z]{3,7}\\s+Miracle", "动物奇迹");
        }
        return translated.strip();
    }

    static boolean containsChinese(String translation) {
        return translation.codePoints().anyMatch(codePoint ->
                Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN);
    }

    String hintsFor(Reading reading, List<String> preceding) {
        String context = comparisonKey(reading.source() + " " + reading.speaker()
                + " " + String.join(" ", preceding));
        StringJoiner hints = new StringJoiner("、");
        int count = 0;
        for (Term term : terminology) {
            if (context.contains(term.comparison())) {
                hints.add(term.japanese() + "＝" + term.chinese());
                context = context.replace(term.comparison(), " ".repeat(term.comparison().length()));
                if (++count == 12) {
                    break;
                }
            }
        }
        return hints.toString();
    }

    private static boolean isJapaneseScript(int codePoint) {
        return switch (Character.UnicodeScript.of(codePoint)) {
            case HIRAGANA, KATAKANA, HAN -> true;
            default -> false;
        };
    }
}
