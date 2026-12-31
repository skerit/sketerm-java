package be.elevenways.sketerm.api;

import be.elevenways.sketerm.json.Json;

import java.time.Duration;
import java.util.Map;

/**
 * One web_input answer: how many events went out, per kind. A key PRESS counts as its two edges.
 *
 * @param replayTime how long the clicks' recorded motion took, null when they were synthesized ({@link Motion})
 */
public record InputResult(int sent, int pointer, int wheel, int key, int text, int click, Duration replayTime) {

    /** An answer without clicks. */
    public InputResult(int sent, int pointer, int wheel, int key, int text) {
        this(sent, pointer, wheel, key, text, 0, null);
    }

    static InputResult decode(Map<String, Object> structured) {
        return new InputResult(count(structured, "sent"), count(structured, "pointer"), count(structured, "wheel"),
                count(structured, "key"), count(structured, "text"), count(structured, "click"),
                Motion.replayTime(structured));
    }

    private static int count(Map<String, Object> structured, String key) {
        Long value = Json.optLong(structured, key);
        return value == null ? 0 : value.intValue();
    }
}
