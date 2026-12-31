package be.elevenways.sketerm.api;

/**
 * What the headless browser gives pages for WebGL, mirroring {@code sketerm mcp --web-webgl}.
 *
 * @author Jelle De Loecker
 * @since  0.1.0
 */
public enum WebglPolicy implements WireValue {

    /** The host's GPU, and without one a software renderer, so WebGL pages keep working. */
    AUTO("auto"),
    /**
     * The host's GPU, or no WebGL at all: what an ordinary browser on that host offers. A site that tells browsers
     * apart refuses the software renderer (Cloudflare's check does).
     */
    HARDWARE("hardware"),
    /** Never WebGL. */
    OFF("off");

    private final String wire;

    WebglPolicy(String wire) {
        this.wire = wire;
    }

    @Override
    public String wire() {
        return this.wire;
    }
}
