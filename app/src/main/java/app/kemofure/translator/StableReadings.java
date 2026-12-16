package app.kemofure.translator;

import android.graphics.Rect;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class StableReadings {
    private static final int FIRST_DIALOGUE_FRAMES = 2;
    private static final int CONFIRM_CHANGE_FRAMES = 3;
    private static final int CONFIRM_SIMILAR_CHANGE_FRAMES = 6;
    private static final int MISSING_FRAMES = 4;
    private final List<Track> tracks = new ArrayList<>();

    private static final class Track {
        GameText.Reading candidate;
        GameText.Reading confirmed;
        int votes;
        int missed;
        int unstable;

        Track(GameText.Reading first) {
            candidate = first;
            votes = 1;
        }

        void observe(GameText.Reading next) {
            missed = 0;
            if (confirmed != null && confirmed.key().equals(next.key())) {
                candidate = confirmed;
                votes = CONFIRM_CHANGE_FRAMES;
                unstable = 0;
            } else if (candidate.key().equals(next.key())) {
                int required = CONFIRM_CHANGE_FRAMES;
                if (confirmed == null && next.dialogue()) {
                    required = FIRST_DIALOGUE_FRAMES;
                } else if (confirmed != null && isSimilarDialogue(confirmed, next)) {
                    required = CONFIRM_SIMILAR_CHANGE_FRAMES;
                }
                if (++votes >= required) {
                    confirmed = candidate = next;
                    votes = CONFIRM_CHANGE_FRAMES;
                    unstable = 0;
                }
            } else {
                candidate = next;
                votes = 1;
                if (++unstable > MISSING_FRAMES) {
                    confirmed = null;
                }
            }
        }
    }

    List<GameText.Reading> update(List<GameText.Reading> frame) {
        Set<Track> seen = new HashSet<>();
        for (GameText.Reading reading : frame) {
            Track match = findTrack(reading, seen);
            if (match == null) {
                match = new Track(reading);
                tracks.add(match);
            } else {
                match.observe(reading);
            }
            seen.add(match);
        }
        tracks.removeIf(track -> !seen.contains(track) && ++track.missed >= MISSING_FRAMES);
        return tracks.stream().map(track -> track.confirmed).filter(reading -> reading != null).toList();
    }

    void clear() {
        tracks.clear();
    }

    private Track findTrack(GameText.Reading reading, Set<Track> seen) {
        Rect incoming = reading.bounds();
        Track match = null;
        int nearest = Integer.MAX_VALUE;
        for (Track track : tracks) {
            if (seen.contains(track) || track.candidate.scene() != reading.scene()) {
                continue;
            }
            Rect existing = track.candidate.bounds();
            int tolerance = Math.max(9, Math.min(incoming.height(), existing.height()) / 2);
            int dx = Math.abs(incoming.left - existing.left);
            int dy = Math.abs(incoming.top - existing.top);
            if (dx <= tolerance && dy <= tolerance && dx + dy < nearest) {
                match = track;
                nearest = dx + dy;
            }
        }
        return match;
    }

    private static boolean isSimilarDialogue(GameText.Reading first, GameText.Reading next) {
        if (!first.dialogue() || first.scene() != next.scene() || !first.speaker().equals(next.speaker())) {
            return false;
        }
        String previous = GameText.comparisonKey(first.source());
        String incoming = GameText.comparisonKey(next.source());
        if (Math.min(previous.length(), incoming.length()) < 14
                || Math.abs(previous.length() - incoming.length()) > 1) {
            return false;
        }
        String shorter = previous.length() <= incoming.length() ? previous : incoming;
        String longer = previous.length() <= incoming.length() ? incoming : previous;
        int left = 0;
        int right = 0;
        int changes = 0;
        while (left < shorter.length() && right < longer.length()) {
            if (shorter.charAt(left) == longer.charAt(right)) {
                left++;
                right++;
            } else {
                if (++changes > 1 || Character.isDigit(shorter.charAt(left))
                        || Character.isDigit(longer.charAt(right))) {
                    return false;
                }
                if (shorter.length() == longer.length()) {
                    left++;
                }
                right++;
            }
        }
        return changes + (longer.length() - right) <= 1;
    }
}
