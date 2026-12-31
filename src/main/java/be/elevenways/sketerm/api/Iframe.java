package be.elevenways.sketerm.api;

import be.elevenways.sketerm.json.Json;

import java.util.Map;

/**
 * A frame of a page, as the browser engine knows it. Everything but the box is what the page wrote.
 *
 * @param src as the page wrote it, so it may be relative; empty when it wrote none
 * @param box where the frame's own content stands in the viewport, null when the frame is not drawn
 *
 * @author Jelle De Loecker
 * @since  0.1.0
 */
public record Iframe(String src, String name, String title, Box box) {

    /**
     * A box of the viewport in logical pixels; it may lie outside of it.
     */
    public record Box(int x, int y, int width, int height) {
    }

    static Iframe decode(Map<String, Object> raw) {

        Box box = null;

        if (Json.optLong(raw, "x") != null) {
            box = new Box(number(raw, "x"), number(raw, "y"), number(raw, "width"), number(raw, "height"));
        }

        return new Iframe(Json.optStr(raw, "src"), Json.optStr(raw, "name"), Json.optStr(raw, "title"), box);
    }

    private static int number(Map<String, Object> raw, String key) {

        Long value = Json.optLong(raw, key);

        if (value == null) {
            throw new ProtocolMismatchException("A frame of web_iframes has an x and no " + key);
        }

        return Math.toIntExact(value);
    }
}
