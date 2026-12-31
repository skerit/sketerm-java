package be.elevenways.sketerm.api;

import be.elevenways.sketerm.mcp.McpSession;
import be.elevenways.sketerm.process.SketermProcess;
import be.elevenways.sketerm.rpc.JsonRpcConnection;
import be.elevenways.sketerm.rpc.CallTimeoutException;
import be.elevenways.sketerm.rpc.SketermTransport;
import be.elevenways.sketerm.rpc.StdioTransport;

import java.time.Duration;
import java.util.List;

/**
 * A launched Sketerm server: process, transport, connection and session composed as one closeable.
 *
 * Closing tears the stack down in order and cannot hang: the process layer ends in a
 * force-kill.
 */
public final class Sketerm implements AutoCloseable {

    /** What `sketerm mcp` prints and exits with for a flag it does not know (since 2026-07). */
    private static final String UNKNOWN_FLAG_MESSAGE = "sketerm mcp: unknown flag";
    private static final int UNKNOWN_FLAG_EXIT = 2;
    /** Its stdout closing (the handshake's failure) races its exit status. */
    private static final long UNKNOWN_FLAG_EXIT_WAIT_MS = 2_000;

    private final SketermOptions options;
    private final SketermProcess process;
    private final JsonRpcConnection connection;
    private final McpSession session;
    private final Browser browser;
    private final Agents agents;
    private final ToolCalls calls;

    private volatile boolean closed;
    /** Whether the server hands out route exits, read at the first need: its own tool, it stays so for its life. */
    private volatile Boolean routeExits;

    private Sketerm(SketermOptions options,
                    SketermProcess process,
                    JsonRpcConnection connection,
                    McpSession session) {
        this.options = options;
        this.process = process;
        this.connection = connection;
        this.session = session;
        this.calls = new ToolCalls(session, options.defaultTimeout());
        this.browser = new Browser(this.calls);
        this.agents = new Agents(this.calls);
    }

    /**
     * Launch `sketerm mcp` with the default options.
     */
    public static Sketerm launch() {
        return launch(SketermOptions.defaults());
    }

    /**
     * Spawn the child and complete the MCP handshake.
     *
     * A server that predates {@link SketermOptions#STRUCTURED_FLAG} refuses it as an unknown flag
     * before it speaks MCP (exit 2), so that one refusal relaunches it with
     * {@link SketermOptions#legacyCommand()}: such a server always sends structuredContent.
     *
     * @throws be.elevenways.sketerm.process.SketermProcessException when the binary cannot start
     * @throws be.elevenways.sketerm.mcp.McpException when the handshake fails
     * @throws UnavailableException when {@link SketermOptions.Builder#webgl} is set and this Sketerm refused a flag
     */
    public static Sketerm launch(SketermOptions options) {

        Sketerm sketerm = start(options, options.command(), true);

        return sketerm != null ? sketerm : start(options, options.legacyCommand(), false);
    }

    /**
     * @return null when {@code flagMayBeUnknown} and the child refused the structured flag as unknown
     */
    private static Sketerm start(SketermOptions options, List<String> command, boolean flagMayBeUnknown) {

        SketermProcess process = SketermProcess.start(command,
                options.workingDirectory(),
                options.environment());

        JsonRpcConnection connection = new JsonRpcConnection(new StdioTransport(process));

        try {
            return handshake(options, process, connection);
        } catch (RuntimeException e) {
            // A handshake that ran out of time is no unknown-flag refusal, which ends the child at once.
            boolean refused = (flagMayBeUnknown || options.webgl() != null) && !(e instanceof CallTimeoutException)
                    && refusedAsUnknownFlag(process);
            connection.close();

            if (refused && flagMayBeUnknown) {
                return null;
            }

            // Sketerm does not say which flag it was
            if (refused) {
                throw new UnavailableException("Sketerm does not know every flag it was started with, and "
                        + SketermOptions.WEBGL_FLAG + " needs one newer than 0.2.8; nothing was started", null, false,
                        e);
            }

            throw e;
        }
    }

    /**
     * Whether the child exited the way an older `sketerm mcp` answers any flag it does not know.
     */
    static boolean refusedAsUnknownFlag(SketermProcess process) {

        Integer code = process.exitCodeWithin(UNKNOWN_FLAG_EXIT_WAIT_MS);

        return code != null && code == UNKNOWN_FLAG_EXIT
                && process.getStderrTail().stream().anyMatch(line -> line.contains(UNKNOWN_FLAG_MESSAGE));
    }

    /**
     * Complete the MCP handshake over a transport someone else opened: a scripted server in a test,
     * or a future non-stdio transport. {@link #process()} is then null; closing closes the transport.
     *
     * @throws be.elevenways.sketerm.mcp.McpException when the handshake fails
     */
    public static Sketerm connect(SketermOptions options, SketermTransport transport) {

        JsonRpcConnection connection = new JsonRpcConnection(transport);

        try {
            return handshake(options, null, connection);
        } catch (RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    /**
     * Completes the MCP handshake within {@link SketermOptions#startTimeout()}, then applies the default per-call
     * deadline.
     */
    private static Sketerm handshake(SketermOptions options, SketermProcess process, JsonRpcConnection connection) {

        Duration start = options.startTimeout();

        if (start != null) {
            connection.setTimeoutMs(start.toMillis());
        }

        McpSession session = McpSession.initialize(connection);
        Duration timeout = options.defaultTimeout();
        connection.setTimeoutMs(timeout != null ? timeout.toMillis() : JsonRpcConnection.DEFAULT_TIMEOUT_MS);

        return new Sketerm(options, process, connection, session);
    }

    public SketermOptions options() {
        return this.options;
    }

    /**
     * The browser face; every web_* call goes through it.
     */
    public Browser browser() {
        return this.browser;
    }

    /**
     * The sub-agent face; every agent_* call it models goes through it. The server must publish the agent tool group
     * ({@link SketermOptions.Builder#toolGroups}).
     */
    public Agents agents() {
        return this.agents;
    }

    /**
     * The proxy connections made outside the browser dial to leave through a route ({@link RouteExit}).
     *
     * @throws InvalidArgsException when the route is outside {@link Routes#GRAMMAR}
     * @throws UnavailableException when this server has no exit for it
     */
    public RouteExit routeExit(String route) {
        Routes.require(route);
        return RouteExit.ask(this.calls, route, this.supportsRouteExit());
    }

    /**
     * @return whether this server hands out route exits (capabilities.web_route_exit), read once per server: the tool
     *         is the server's own, never a helper's that starts later
     */
    public boolean supportsRouteExit() {
        Boolean known = this.routeExits;
        if (known == null) {
            known = RouteExit.supported(this.calls);
            this.routeExits = known;
        }
        return known;
    }

    /**
     * The session underneath, for tools this face does not model yet.
     */
    public McpSession session() {
        return this.session;
    }

    public JsonRpcConnection connection() {
        return this.connection;
    }

    /**
     * @return the child process, or null for a server reached through {@link #connect}
     */
    public SketermProcess process() {
        return this.process;
    }

    /**
     * @return the server name from the handshake, or null when it sent none
     */
    public String serverName() {
        return this.session.getServerName();
    }

    /**
     * @return the server version from the handshake, or null when it sent none
     */
    public String serverVersion() {
        return this.session.getServerVersion();
    }

    /**
     * @return whether the server still answers: not closed, its connection not failed and its child (if any) alive
     */
    public boolean isAlive() {
        return !this.closed && this.connection.isOpen() && (this.process == null || this.process.isAlive());
    }

    /**
     * Close the session, which closes the connection, the transport and finally the child.
     */
    @Override
    public void close() {

        if (this.closed) {
            return;
        }

        this.closed = true;
        this.calls.closeStreams(null);
        this.session.close();
    }
}
