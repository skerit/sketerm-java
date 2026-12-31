package be.elevenways.sketerm.api;

import be.elevenways.sketerm.json.Json;

import java.time.Instant;
import java.util.Map;

/**
 * One cookie of a page's profile, with every attribute it was set with.
 *
 * A value is a SECRET: whoever has it is signed in. {@link #toString()} leaves it out, so a cookie that ends up in a
 * log line does not take it along; the record's other parts are safe to show.
 *
 * @param value null unless it was asked for ({@link Page#cookiesWithValues})
 * @param valueLength how long the value is, known either way
 * @param domain with a leading dot the cookie is also the subdomains'; without, that host's alone
 * @param expires null for a cookie that ends with the browser
 * @param sameSite Strict, Lax or None; null when the site named none
 * @param partitionSite the site in the address bar a partitioned cookie belongs to; null for any other
 * @param partitionCrossSite whether it was partitioned for a frame below a frame of another site
 *
 * @author Jelle De Loecker
 * @since  0.1.0
 */
public record Cookie(String name,
                     String value,
                     int valueLength,
                     String domain,
                     String path,
                     Instant expires,
                     boolean httpOnly,
                     boolean secure,
                     String sameSite,
                     String priority,
                     String partitionSite,
                     boolean partitionCrossSite) {

    static Cookie decode(Map<String, Object> raw) {

        Long expires = Json.optLong(raw, "expires");
        Long length = Json.optLong(raw, "value_length");

        if (length == null) {
            throw new ProtocolMismatchException("A cookie of web_cookies has no value_length");
        }

        return new Cookie(Json.str(raw, "name"), Json.optStr(raw, "value"), Math.toIntExact(length),
                Json.str(raw, "domain"), Json.str(raw, "path"),
                expires == null ? null : Instant.ofEpochSecond(expires),
                Json.optBool(raw, "http_only", false), Json.optBool(raw, "secure", false),
                Json.optStr(raw, "same_site"), Json.optStr(raw, "priority"), Json.optStr(raw, "partition_site"),
                Json.optBool(raw, "partition_cross_site", false));
    }

    /**
     * @return whether the site asked for the cookie to be kept apart per site in the address bar (CHIPS)
     */
    public boolean partitioned() {
        return this.partitionSite != null;
    }

    @Override
    public String toString() {
        return "Cookie[" + this.name + " (" + this.valueLength + " bytes), domain=" + this.domain + ", path=" + this.path
                + ", expires=" + this.expires + ", httpOnly=" + this.httpOnly + ", secure=" + this.secure
                + ", sameSite=" + this.sameSite + ", partitionSite=" + this.partitionSite + "]";
    }
}
