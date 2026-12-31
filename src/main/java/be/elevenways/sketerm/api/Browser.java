package be.elevenways.sketerm.api;

import be.elevenways.sketerm.json.Json;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The browser face of a session: it opens views and lists the ones that are open.
 *
 * With a GUI attached these are the user's own tabs; headless they are views this server's own
 * browser engine hosts. Either way a view is a {@link Page} addressed by an integer handle.
 */
public final class Browser {

    private final ToolCalls calls;

    Browser(ToolCalls calls) {
        this.calls = calls;
    }

    /**
     * Open a new view on a url and wait for that first navigation to settle.
     *
     * A successful but slow open can return a live page without its first semantic tree;
     * {@link Page#lastSnapshot()} is then null and {@link Page#openingSnapshotError()} says why.
     *
     * @throws ProtocolMismatchException when the answer carries no view handle
     */
    public Page openPage(String url) {
        return this.openPage(url, OpenOptions.defaults());
    }

    /**
     * @param options the viewport, identity, settle budget and enforced policy; null means the
     *                server's defaults
     * @throws UnavailableException when a policied open meets a helper without the net-policy
     *         capability - NOTHING is opened, there is deliberately no unpoliced fallback
     * @throws ConflictException when the helper cannot hold another policy (its table is full);
     *         the view is closed again un-navigated
     * @throws UnavailableException when a captured open meets a helper without the capture
     *         capability, or a GUI - NOTHING is opened, there is deliberately no uncaptured fallback
     * @throws InvalidArgsException when the server refuses the capture filter (a bad url_regex)
     * @throws UnavailableException when the server returned a handle that is no longer an open view
     */
    public Page openPage(String url, OpenOptions options) {
        if (options != null && options.maxFps() != null) {
            require(this.supportsMaxFps(), "web_max_fps", "web_open", "nothing was opened");
        }
        if (options != null && options.hideScrollbars()) {
            require(this.supportsHiddenScrollbars(), "web_hide_scrollbars", "web_open", "nothing was opened");
        }

        boolean untrusted = options != null && options.policy() != null && options.policy().requiresUntrusted();
        if (untrusted) {
            require(this.supportsUntrusted(), "web_untrusted", "web_open", "nothing was opened");
        }
        Map<String, Object> arguments = ToolCalls.args();
        ToolCalls.put(arguments, "url", url);

        if (options != null) {
            ToolCalls.put(arguments, "width", options.width());
            ToolCalls.put(arguments, "height", options.height());
            ToolCalls.putTimeout(arguments, options.timeout());
            ToolCalls.put(arguments, "route", options.route());
            ToolCalls.put(arguments, "color_scheme", options.colorScheme() == null ? null
                    : options.colorScheme().wire());
            ToolCalls.put(arguments, "max_fps", options.maxFps());
            if (options.hideScrollbars()) arguments.put("hide_scrollbars", true);
            ToolCalls.put(arguments, "device_scale_factor", options.deviceScaleFactor());
            if (untrusted && options.route() == null) arguments.put("route", "direct");

            if (options.profile() != null) {
                arguments.put("profile", ProfileNames.require(options.profile(), "web_open"));
            }

            if (options.ephemeral()) {
                arguments.put("ephemeral", true);
            }

            if (!options.openingSnapshot()) {
                arguments.put("snapshot", "none");
            }

            if (options.policy() != null) {
                arguments.put("policy", options.policy().toWire());
            }

            if (options.capture() != null) {
                arguments.put("capture", options.capture().toWire());
            }
        }

        Map<String, Object> structured = this.calls.structured("web_open", arguments);
        int handle = Handles.of(structured, "web_open");

        try {
            if (options != null && options.maxFps() != null
                    && !Long.valueOf(options.maxFps().longValue()).equals(Json.optLong(structured, "max_fps"))) {
                throw new ProtocolMismatchException("web_open did not acknowledge max_fps: " + options.maxFps());
            }
            if (options != null && options.colorScheme() != null
                    && !options.colorScheme().wire().equals(Json.optStr(structured, "color_scheme"))) {
                throw new ProtocolMismatchException("web_open did not acknowledge color_scheme: "
                        + options.colorScheme().wire());
            }
            if (options != null && options.hideScrollbars() && !Boolean.TRUE.equals(structured.get("hide_scrollbars"))) {
                throw new ProtocolMismatchException("web_open did not acknowledge hide_scrollbars");
            }
            // The server keeps it in thousandths.
            if (options != null && options.deviceScaleFactor() != null
                    && !(structured.get("device_scale_factor") instanceof Number scale
                    && Math.abs(scale.doubleValue() - options.deviceScaleFactor()) < 0.001)) {
                throw new ProtocolMismatchException("web_open did not acknowledge device_scale_factor: "
                        + options.deviceScaleFactor());
            }
            // A view opened on another route than asked is browsing somewhere the caller did
            // not choose; a proxy route must be confirmed outright.
            String asked = options == null ? null : options.route();
            String echoed = Json.optStr(structured, "route");
            if (asked != null && (echoed != null ? !echoed.equals(asked) : Routes.isProxy(asked))) {
                throw new ProtocolMismatchException("web_open opened the view on route " + echoed
                        + ", not the requested " + asked);
            }
            if (untrusted) {
                NetworkPolicy installed = NetworkPolicy.decode(structured);
                if (!Boolean.TRUE.equals(structured.get("untrusted"))
                        || !Boolean.TRUE.equals(structured.get("policy_active"))
                        || installed == null || !installed.requiresUntrusted()) {
                    throw new ProtocolMismatchException("web_open did not acknowledge an active untrusted install");
                }
            }
            Snapshot opening = structured.containsKey("snapshot")
                    ? Snapshot.decode(handle, structured, "web_open") : null;
            Map<String, Object> pageFacts = structured;

            if (opening == null) {
                PageInfo live = listPages(this.calls).stream()
                        .filter(info -> info.handle() == handle)
                        .findFirst()
                        .orElseThrow(() -> new UnavailableException("web_open returned handle "
                                + handle + " but web_tabs says that view is not open; the browser"
                                + " helper did not finish creating it", "web_open", true, null));

                // web_tabs was read after web_open, so its changing page facts are fresher. Keep
                // web_open's backend, document and policy detail for keys PageInfo does not carry.
                pageFacts = new LinkedHashMap<>(structured);
                pageFacts.putAll(live.toFacts());
            }

            Page page = new Page(this.calls, handle, pageFacts, opening);
            if (untrusted && !page.policy().untrusted()) {
                throw new ProtocolMismatchException("web_policy did not confirm the acknowledged untrusted policy");
            }
            return page;
        } catch (RuntimeException failure) {
            // A successful web_open already minted this handle. Never turn a decode disagreement
            // into a view the caller cannot address or close.
            Map<String, Object> close = ToolCalls.args();
            close.put("pane", handle);

            try {
                this.calls.structured("web_close", close);
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }

            throw failure;
        }
    }

    /**
     * Open a blank view.
     */
    public Page openPage() {
        return this.openPage(null, OpenOptions.defaults());
    }

    /**
     * @return every open view, the current one flagged
     */
    public List<PageInfo> pages() {
        return listPages(this.calls);
    }

    /**
     * Address an already-open view.
     *
     * @throws NotFoundException when no view has that handle
     */
    public Page page(int handle) {

        for (PageInfo info : this.pages()) {
            if (info.handle() == handle) {
                return this.page(info);
            }
        }

        throw new NotFoundException("No open view has handle " + handle, "web_tabs", false, null);
    }

    /**
     * Address a view {@link #pages()} listed, without listing them again.
     */
    public Page page(PageInfo info) {
        return new Page(this.calls, info.handle(), info.toFacts(), null);
    }

    /**
     * @return the view a web_* call with no handle would address, or null when none is open
     */
    public Page currentPage() {

        for (PageInfo info : this.pages()) {
            if (info.current()) {
                return this.page(info);
            }
        }

        return null;
    }

    /**
     * The named persistent browsing identities this server can open views in.
     *
     * A profile is created by opening a view in it, so this lists what has been used, not what
     * could be. Headless only: with a GUI attached the browser's identity containers are the
     * user's own and the tool refuses.
     *
     * @throws UnavailableException with a GUI attached, or when the profile store cannot be opened
     */
    public ProfileList profiles() {
        return ProfileList.decode(this.calls.structured("web_profiles", ToolCalls.args()));
    }

    /**
     * Erase a profile's cookies, logins and cache. Irreversible.
     *
     * The name stays usable: the next open with it starts from an empty, freshly allocated jar
     * behind a new context id.
     *
     * @throws ConflictException while any open view still holds the profile; close them first
     * @throws NotFoundException when no profile has that name
     * @throws InvalidArgsException when the name breaks {@link ProfileNames}
     */
    public ProfileResetResult resetProfile(String name) {

        Map<String, Object> arguments = ToolCalls.args();
        arguments.put("profile", ProfileNames.require(name, "web_profile_reset"));

        return ProfileResetResult.decode(this.calls.structured("web_profile_reset", arguments));
    }

    /**
     * Commit every persistent jar (each named profile's cookies and logins, and this instance's own) to disk now,
     * while the views stay open; a crash afterwards keeps them.
     *
     * Site storage (localStorage) keeps the engine's own cadence. Headless only.
     *
     * @throws UnavailableException with a GUI attached, or when the browser helper cannot flush on request
     * @throws TimeoutException when the engine did not confirm the flush in time; the save is then unconfirmed
     */
    public ProfileSaveResult saveProfiles() {
        return this.saveProfiles(null);
    }

    /**
     * @param timeout how long the server waits for the engine's confirmation, null for its default (10s); the server
     *                clamps it at 120s
     * @see #saveProfiles()
     */
    public ProfileSaveResult saveProfiles(Duration timeout) {

        Map<String, Object> arguments = ToolCalls.args();
        ToolCalls.putTimeout(arguments, timeout);

        return ProfileSaveResult.decode(this.calls.structured("web_profile_save", arguments));
    }

    /**
     * Register a profile's SESSION-DEFAULT network policy, applied by every later open in that
     * profile whose own call carries no policy.
     *
     * The registration is in memory and gone when the server exits - deliberately, since a
     * durable copy could be silently lost by a store rebuild - which is what the answer's
     * {@link ProfilePolicy#durable()} keeps saying out loud.
     *
     * @throws UnavailableException with a GUI attached: policies are a headless-only feature
     * @throws InvalidArgsException when the name breaks {@link ProfileNames}
     */
    public ProfilePolicy setProfilePolicy(String name, NetworkPolicy policy) {

        if (policy.requiresUntrusted()) {
            throw new InvalidArgsException("Untrusted policies cannot be named-profile defaults",
                    "web_policy_set", false, null);
        }
        Map<String, Object> arguments = ToolCalls.args();
        arguments.put("profile", ProfileNames.require(name, "web_policy_set"));
        arguments.put("policy", policy.toWire());

        return ProfilePolicy.decode(name, this.calls.structured("web_policy_set", arguments));
    }

    /**
     * Read back a profile's registered session-default policy.
     *
     * @throws NotFoundException when the profile has no session default registered
     */
    public ProfilePolicy profilePolicy(String name) {

        Map<String, Object> arguments = ToolCalls.args();
        arguments.put("profile", ProfileNames.require(name, "web_policy"));

        return ProfilePolicy.decode(name, this.calls.structured("web_policy", arguments));
    }

    /**
     * Preflight: whether this server can run the web_* tools at all (a helper it can start, or a GUI).
     *
     * @return the capabilities report's web flag, false when the server names none
     */
    public boolean isAvailable() {
        return this.capability("web");
    }

    /**
     * Preflight: whether the web tools drive this server's own headless helper rather than a GUI the
     * user owns (the {@code web_gui} grant), where policies, profiles and capture are refused.
     *
     * Before the first web call a real server reports web_backend "not_yet_determined", so the
     * answer reads the grant: headless unless web_gui is true or the backend is already "gui".
     */
    public boolean isHeadless() {
        Map<String, Object> capabilities = this.calls.structured("capabilities", ToolCalls.args());
        return !Boolean.TRUE.equals(capabilities.get("web_gui")) && !"gui".equals(capabilities.get("web_backend"));
    }

    /**
     * Preflight: whether this server advertises named browsing profiles at all.
     *
     * Worth asking before offering the feature, since a refusal is fail-closed and opens
     * nothing rather than falling back to the shared jar.
     *
     * @return the capabilities report's web_profiles flag, false when the server names none
     */
    public boolean supportsProfiles() {
        return this.capability("web_profiles");
    }

    /**
     * Preflight: whether this server can download a url through a view's own browser.
     *
     * False also means {@link Page#downloads()} has nothing to list, since a helper without the
     * capability answers no download at all.
     *
     * @return the capabilities report's web_downloads flag, false when the server names none
     */
    public boolean supportsDownloads() {
        return this.capability("web_downloads");
    }

    /**
     * Preflight: whether {@link Page#printPdf} can print a view on the sheet its CSS {@code @page} rule sizes, without
     * engine margins ({@link PrintOptions#cssPage()}).
     *
     * AIDEV-NOTE: web_print_pdf_css_page is null until the headless helper's handshake, and null answers true: before
     * the helper started no one can know whether it is too old for the layout flags. Ask again once a view is open
     * for the helper's own answer; a helper that is too old refuses the flags at print (UnavailableException) rather
     * than print on the wrong paper. A report without the fact predates the flags.
     *
     * @return web_print_pdf true and web_print_pdf_css_page true, or null before the helper started
     */
    public boolean supportsPrintPdfCssPage() {
        Map<String, Object> capabilities = this.calls.structured("capabilities", ToolCalls.args());
        return fact(capabilities, "web_print_pdf") && capabilities.containsKey("web_print_pdf_css_page")
                && (capabilities.get("web_print_pdf_css_page") == null || fact(capabilities, "web_print_pdf_css_page"));
    }

    /**
     * Preflight: whether this server can capture the response bodies a view's page receives.
     *
     * Worth asking before offering the feature, since a captured open is fail-closed: without the
     * capability NOTHING is opened.
     *
     * @return the capabilities report's web_capture flag, false when the server names none (or a
     *         GUI is attached: capture is headless only)
     */
    public boolean supportsCapture() {
        return this.capability("web_capture");
    }

    /**
     * Preflight: whether {@link Page#input} can drive this server's views by hand (headless only).
     *
     * @return the capabilities report's web_input flag, false when the server names none
     */
    public boolean supportsInput() {
        return this.capability("web_input");
    }

    /**
     * Preflight: whether {@link Page#frame} can stream this server's painted frames (headless only).
     *
     * @return the capabilities report's web_frames flag, false when the server names none
     */
    public boolean supportsFrames() {
        return this.capability("web_frames");
    }

    /**
     * Missing or null web_stream means the server cannot offer binary page streams.
     *
     * @author Jelle De Loecker
     * @since 0.1.0
     */
    public boolean supportsStreams() {
        return this.capability("web_stream");
    }

    /** Missing or false web_max_fps means explicit headless caps are unsupported. */
    public boolean supportsMaxFps() {
        return this.capability("web_max_fps");
    }

    /** Whether headless opens can hide the page scrollbars (web_hide_scrollbars); missing means unsupported. */
    public boolean supportsHiddenScrollbars() {
        return this.capability("web_hide_scrollbars");
    }

    /**
     * Whether {@link Page#screenshot()} shows a frame drawn after it was called ({@link Screenshot#repainted}) and not
     * the last one there was.
     *
     * AIDEV-NOTE: web_screenshot_repaint is null until the headless helper's handshake, and null answers true, as
     * {@link #supportsPrintPdfCssPage()} does: what each picture says of itself decides.
     *
     * @return web_screenshot_repaint true, or null before the helper started; false when the server names none
     */
    public boolean supportsRepaintedScreenshots() {
        Map<String, Object> capabilities = this.calls.structured("capabilities", ToolCalls.args());
        return capabilities.containsKey("web_screenshot_repaint")
                && (capabilities.get("web_screenshot_repaint") == null || fact(capabilities, "web_screenshot_repaint"));
    }

    /** Build/platform support for Linux headless untrusted loading; absent means unsupported. */
    public boolean supportsUntrusted() {
        return this.capability("web_untrusted");
    }

    /**
     * Preflight: whether a policy may let a page's files come from any public host
     * ({@link NetworkPolicy.Builder#publicSubresources()}).
     *
     * @return the capabilities report's web_public_subresources flag, false when the server names none
     */
    public boolean supportsPublicSubresources() {
        return this.capability("web_public_subresources");
    }

    /**
     * Preflight: whether a policy may let a page, or its files, come from any host
     * ({@link NetworkPolicy.Builder#allowAnyHost()}). A helper too old for it refuses the open, and loads nothing.
     *
     * @return the capabilities report's web_policy_any_host flag, false when the server names none
     */
    public boolean supportsAnyHost() {
        return this.capability("web_policy_any_host");
    }

    /** Preflight: whether {@link Page#iframes()} can say where frames stand (headless only). */
    public boolean supportsIframes() {
        return this.capability("web_iframes");
    }

    /** Preflight: whether {@link Page#cookies()} can list a page's cookies (headless only). */
    public boolean supportsCookies() {
        return this.capability("web_cookies");
    }

    /** Preflight: whether {@link Page#input} takes an {@link InputEvent.Click}, with or without recorded motion. */
    public boolean supportsClicks() {
        return takesClicks(this.calls);
    }

    /** A server that takes one says of its helper whether it can replay it, which may be false or not known yet. */
    static boolean takesClicks(ToolCalls calls) {
        return calls.structured("capabilities", ToolCalls.args()).containsKey("web_input_click_replay");
    }

    /**
     * Preflight: whether an {@link InputEvent.Click} can replay recorded motion: {@link #supportsMotionReplay()} and a
     * helper that reaches a place that is no node.
     */
    public boolean supportsReplayedClicks() {
        return this.capability("web_input_click_replay") && this.supportsMotionReplay();
    }

    /**
     * Preflight: whether {@link Motion#REPLAY} can work: a motion pack is loaded, its setup is not broken and the
     * helper, once it runs, replays.
     *
     * @return false when the server names no pack
     */
    public boolean supportsMotionReplay() {
        Map<String, Object> capabilities = this.calls.structured("capabilities", ToolCalls.args());
        return capabilities.get("web_motion") != null && capabilities.get("web_motion_broken") == null
                && (capabilities.get("web_motion_replay") == null || fact(capabilities, "web_motion_replay"));
    }

    /**
     * Current helper's verified installation-acknowledgement support. False also means unknown:
     * web_policy_ack is null before the first helper handshake. An untrusted open verifies it itself.
     */
    public boolean supportsPolicyAcknowledgement() {
        return this.capability("web_policy_ack");
    }

    /**
     * Whether web_network's next_seq is the newest entry a reply covered, so passing it as 'since' lists exactly the
     * entries after it, and log urls are kept whole (web_network_cursor_exact); an older server's next_seq skipped
     * one entry per page and its log cut every url at 256 bytes.
     */
    public boolean supportsExactNetworkCursor() {
        return this.capability("web_network_cursor_exact");
    }

    /**
     * Whether the server answers web calls on different tabs side by side (web_concurrent_tabs.available), so tabs of
     * one browser load and wait in parallel; an older server, or one driving a GUI browser, answers every call after
     * the one before it.
     */
    public boolean supportsConcurrentTabs() {
        return available(this.calls, "web_concurrent_tabs");
    }

    /**
     * @return the {@code available} member of the capabilities report's object fact, false when the fact is missing
     * @throws ProtocolMismatchException when the fact is neither an object nor null
     */
    static boolean available(ToolCalls calls, String fact) {
        Object value = calls.structured("capabilities", ToolCalls.args()).get(fact);
        if (value == null) return false;
        if (!(value instanceof Map<?, ?> facts)) {
            throw new ProtocolMismatchException("capabilities." + fact + " must be an object or null");
        }
        return Boolean.TRUE.equals(facts.get("available"));
    }

    /**
     * The one refusal of a call this Sketerm or its helper is too old for, made before the call goes out: an older
     * server answers an unknown tool or argument with an error that does not say so, or ignores it.
     *
     * @param fact the capabilities fact that would have said it can
     * @param consequence what did not happen
     * @throws UnavailableException when not supported
     */
    static void require(boolean supported, String fact, String tool, String consequence) {
        if (!supported) {
            throw new UnavailableException("Sketerm does not advertise " + fact + "; " + consequence, tool, false,
                    null);
        }
    }

    private boolean capability(String fact) {
        return capability(this.calls, fact);
    }

    /** @return the capabilities report's boolean fact, false when missing or null */
    static boolean capability(ToolCalls calls, String fact) {
        return fact(calls.structured("capabilities", ToolCalls.args()), fact);
    }

    private static boolean fact(Map<String, Object> capabilities, String fact) {
        Object value = capabilities.get(fact);
        if (value == null) return false;
        if (!(value instanceof Boolean supported)) {
            throw new ProtocolMismatchException("capabilities." + fact + " must be boolean or null");
        }
        return supported;
    }

    static List<PageInfo> listPages(ToolCalls calls) {

        Map<String, Object> structured = calls.structured("web_tabs", ToolCalls.args());
        List<Object> raw = Json.optList(structured, "views");
        List<PageInfo> pages = new ArrayList<>();

        if (raw != null) {
            for (Object element : raw) {
                pages.add(PageInfo.decode(Json.asMap(element, "a web_tabs entry")));
            }
        }

        return List.copyOf(pages);
    }
}
