package be.elevenways.sketerm.api;

import be.elevenways.sketerm.json.Json;

import java.time.Duration;
import java.util.Map;

/**
 * How an action's input is produced, mirroring the schema's motion enum.
 *
 * @author Jelle De Loecker
 * @since  0.1.0
 */
public enum Motion implements WireValue {

    /** Synthesized input at once: one move, then the press. */
    DIRECT("direct"),
    /**
     * Recorded motion of a person, from the server's motion pack ({@link SketermOptions.Builder#motionPack}): a
     * reach along a recorded path, recorded press, key and wheel timing. A server that cannot replay refuses the
     * call and does nothing; it never falls back to {@link #DIRECT}.
     */
    REPLAY("replay");

    private final String wire;

    Motion(String wire) {
        this.wire = wire;
    }

    @Override
    public String wire() {
        return this.wire;
    }

    /**
     * @return how long an answer's recorded motion took, or null when its input was synthesized. The answer's
     *         {@code motion} names an outcome (direct, replayed), never the mode that was asked for
     */
    static Duration replayTime(Map<String, Object> structured) {

        if (!"replayed".equals(Json.optStr(structured, "motion"))) {
            return null;
        }

        Long millis = Json.optLong(structured, "motion_ms");

        if (millis == null) {
            throw new ProtocolMismatchException("A replayed answer names no motion_ms");
        }

        return Duration.ofMillis(millis);
    }
}
