package dropper;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HTTP server on the PC.
 *
 * <pre>
 * Phone (any LAN address, needs the session cookie):
 *   GET  /                 page; /?t=TOKEN from the QR sets the cookie, otherwise the PIN form
 *   POST /api/login        body: PIN                -> cookie
 *   POST /api/upload       header X-File-Name, body: file bytes -> inbox/
 *   GET  /api/files        list of outbox/
 *   GET  /api/download     ?name=                   file from outbox/
 * PC (127.0.0.1 only, Host must be localhost, needs the host key):
 *   GET  /host?k=KEY       page with the QR code
 *   GET  /host/api/state, /host/api/qr
 *   POST /host/api/upload  header X-File-Name, body: file bytes -> outbox/
 *   POST /host/api/open, /host/api/newpin, /host/api/ip, /host/api/stop
 * </pre>
 * On stop, empty folders created by this run are removed; received files always stay.
 */
public final class DropServer {

    static final String COOKIE = "dropper_s";
    private static final int MAX_RECENT = 100;
    private static final int BUFFER = 64 * 1024;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private record Received(String name, long size, LocalTime at) {
    }

    private record Saved(String name, long size) {
    }

    private final Config cfg;
    private final Auth auth;
    private final Path base;
    private final List<Path> createdDirs = new ArrayList<>();
    private final Path inbox;
    private final Path outbox;
    private final Path partial;
    private final Map<String, byte[]> web = new HashMap<>();
    private final Deque<Received> received = new ArrayDeque<>();
    private final AtomicLong lastActivity = new AtomicLong(System.nanoTime());
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final CountDownLatch stopped = new CountDownLatch(1);

    private List<Network.Candidate> candidates = List.of();
    private volatile String ip;
    private HttpServer server;
    private ExecutorService workers;
    private ScheduledExecutorService ticker;

    public DropServer(Config cfg, Auth auth) {
        this.cfg = cfg;
        this.auth = auth;
        this.base = cfg.baseDir().toAbsolutePath().normalize();
        this.inbox = base.resolve("inbox");
        this.outbox = base.resolve("outbox");
        this.partial = base.resolve(".partial");
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() throws IOException {
        // bind first: a busy port must fail before any folder is touched
        server = HttpServer.create(new InetSocketAddress(cfg.port()), 0);

        // remember what this run creates: only that may be removed on stop
        for (Path dir : List.of(base, inbox, outbox)) {
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
                createdDirs.add(dir);
            }
        }
        Files.createDirectories(partial);
        deleteContents(partial); // leftovers of a run that was killed
        if (Platform.WINDOWS) {
            try {
                Files.setAttribute(partial, "dos:hidden", true);
            } catch (IOException | UnsupportedOperationException ignored) {
                // cosmetic only
            }
        }
        for (String f : new String[] {"index.html", "login.html", "host.html", "app.js", "login.js", "host.js", "style.css"}) {
            try (InputStream in = DropServer.class.getResourceAsStream("/web/" + f)) {
                if (in == null) throw new IllegalStateException("Missing resource web/" + f);
                web.put(f, in.readAllBytes());
            }
        }

        candidates = Network.lanCandidates();
        ip = cfg.preferredIp() != null ? cfg.preferredIp()
                : candidates.isEmpty() ? "127.0.0.1" : candidates.get(0).ip();

        workers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(workers);
        server.createContext("/", this::handle);
        server.start();

        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "dropper-idle");
            t.setDaemon(true);
            return t;
        });
        ticker.scheduleAtFixedRate(this::checkIdle, 5, 5, TimeUnit.SECONDS);
    }

    public void stop() {
        if (!stopping.compareAndSet(false, true)) return;
        if (ticker != null) ticker.shutdownNow();
        if (server != null) server.stop(1);
        if (workers != null) workers.shutdownNow();
        cleanupFolders();
        stopped.countDown();
    }

    /**
     * Removes what Dropper made and what holds nothing: partial uploads, empty inbox/ and outbox/,
     * and the base folder if this run created it. Files are never deleted, only empty folders.
     */
    private void cleanupFolders() {
        deleteContents(partial);
        deleteIfEmpty(partial);
        deleteIfEmpty(outbox);
        deleteIfEmpty(inbox);
        if (createdDirs.contains(base)) deleteIfEmpty(base);
        if (Files.isDirectory(inbox)) System.out.println("Received files are kept in " + inbox);
        if (Files.isDirectory(outbox)) System.out.println("Outbox kept, it is not empty: " + outbox);
    }

    private static void deleteContents(Path dir) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            for (Path p : files) Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // missing folder or a file still open: best effort
        }
    }

    private static void deleteIfEmpty(Path dir) {
        try {
            Files.deleteIfExists(dir); // a non-empty folder throws and stays
        } catch (IOException notEmptyOrBusy) {
            // keep it
        }
    }

    public void awaitStop() throws InterruptedException {
        stopped.await();
    }

    public boolean isStopped() {
        return stopped.getCount() == 0;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public Path inbox() {
        return inbox;
    }

    public Path outbox() {
        return outbox;
    }

    public List<Network.Candidate> candidates() {
        return candidates;
    }

    public String plainUrl() {
        return "http://" + ip + ":" + port() + "/";
    }

    public String phoneUrl() {
        return plainUrl() + "?t=" + auth.sessionToken();
    }

    public String hostUrl() {
        return "http://127.0.0.1:" + port() + "/host?k=" + auth.hostKey();
    }

    private void touch() {
        lastActivity.set(System.nanoTime());
    }

    private long remainingSeconds() {
        if (cfg.idleTimeout().isZero()) return -1;
        long idle = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastActivity.get());
        return Math.max(0, cfg.idleTimeout().toSeconds() - idle);
    }

    private void checkIdle() {
        if (remainingSeconds() == 0) {
            System.out.println("No activity for " + cfg.idleTimeout().toMinutes() + " min, stopping.");
            stop();
        }
    }

    // ---------------------------------------------------------------- routing

    private void handle(HttpExchange ex) {
        try {
            Headers h = ex.getResponseHeaders();
            h.set("X-Content-Type-Options", "nosniff");
            h.set("X-Frame-Options", "DENY");
            h.set("Referrer-Policy", "no-referrer");
            h.set("Cache-Control", "no-store");
            h.set("Content-Security-Policy",
                    "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; frame-ancestors 'none'");

            String path = ex.getRequestURI().getPath();
            if (path.equals("/host") || path.startsWith("/host/")) {
                host(ex, path);
                return;
            }
            switch (path) {
                case "/" -> root(ex);
                case "/app.js", "/login.js", "/host.js" -> staticFile(ex, path.substring(1), "text/javascript; charset=utf-8");
                case "/style.css" -> staticFile(ex, "style.css", "text/css; charset=utf-8");
                case "/api/login" -> login(ex);
                case "/api/upload" -> upload(ex);
                case "/api/files" -> files(ex);
                case "/api/download" -> download(ex);
                default -> text(ex, 404, "Not found");
            }
        } catch (Exception e) {
            if (!stopping.get()) System.err.println("Request failed: " + e);
            try {
                text(ex, 500, "Internal error");
            } catch (Exception ignored) {
                // headers already sent or connection gone
            }
        } finally {
            ex.close();
        }
    }

    // ---------------------------------------------------------------- phone side

    private void root(HttpExchange ex) throws IOException {
        if (!method(ex, "GET")) return;
        if (phoneAuthed(ex)) {
            touch();
            bytes(ex, 200, "text/html; charset=utf-8", web.get("index.html"));
            return;
        }
        String t = query(ex).get("t");
        if (t != null && auth.isSessionToken(t)) {
            touch();
            setSessionCookie(ex);
            ex.getResponseHeaders().set("Location", "/"); // token leaves the address bar and history
            ex.sendResponseHeaders(303, -1);
            return;
        }
        bytes(ex, 200, "text/html; charset=utf-8", web.get("login.html"));
    }

    private void login(HttpExchange ex) throws IOException {
        if (!method(ex, "POST") || !apiHeader(ex)) return;
        String pin = new String(readLimited(ex.getRequestBody(), 32), StandardCharsets.UTF_8);
        boolean wasLocked = auth.pinLocked();
        switch (auth.tryPin(pin)) {
            case OK -> {
                touch();
                // the PIN is one-time: the console must not keep showing the used one
                System.out.println("Phone signed in with PIN from " + remote(ex) + ". Next PIN: " + auth.pin());
                setSessionCookie(ex);
                ex.sendResponseHeaders(204, -1);
            }
            case WRONG -> {
                System.out.println("Wrong PIN from " + remote(ex) + ", attempts left: " + auth.attemptsLeft());
                json(ex, 403, "{\"left\":" + auth.attemptsLeft() + "}");
            }
            case LOCKED -> {
                if (!wasLocked) {
                    System.out.println("PIN login LOCKED after " + Auth.MAX_PIN_FAILURES
                            + " wrong attempts (last from " + remote(ex) + "). Press 'Новый PIN' on the PC page.");
                }
                json(ex, 423, "{\"left\":0}");
            }
        }
    }

    private void upload(HttpExchange ex) throws IOException {
        if (!method(ex, "POST") || !phoneApi(ex)) return;
        touch();
        Saved saved = receive(ex, inbox, cfg.maxUploadBytes());
        if (saved == null) return;
        Platform.markOfTheWeb(inbox.resolve(saved.name()));
        synchronized (received) {
            received.addFirst(new Received(saved.name(), saved.size(), LocalTime.now().truncatedTo(ChronoUnit.SECONDS)));
            while (received.size() > MAX_RECENT) received.removeLast();
        }
        System.out.println("Received " + saved.name() + " (" + saved.size() + " bytes) from " + remote(ex));
        json(ex, 201, savedJson(saved));
    }

    /**
     * Streams the request body into {@code dir} under a cleaned, free name (header X-File-Name).
     * Used by the phone (to inbox/) and by the PC page (to outbox/).
     * Returns {@code null} when an error response has already been sent.
     */
    private Saved receive(HttpExchange ex, Path dir, long maxBytes) throws IOException {
        String declared = ex.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                if (Long.parseLong(declared.trim()) > maxBytes) {
                    text(ex, 413, "Too large");
                    return null;
                }
            } catch (NumberFormatException e) {
                text(ex, 400, "Bad Content-Length");
                return null;
            }
        }
        String name = FileNames.sanitize(decode(ex.getRequestHeaders().getFirst("X-File-Name")));

        Files.createDirectories(partial); // the user may have deleted it while running
        Path part = partial.resolve(UUID.randomUUID() + ".part");
        long size = 0;
        boolean kept = false;
        try {
            try (InputStream in = ex.getRequestBody();
                 OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE_NEW)) {
                byte[] buf = new byte[BUFFER];
                long sinceTouch = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    size += n;
                    if (size > maxBytes) {
                        text(ex, 413, "Too large");
                        return null;
                    }
                    out.write(buf, 0, n);
                    sinceTouch += n;
                    if (sinceTouch > 8 * 1024 * 1024) {
                        touch(); // a long upload is activity, not idleness
                        sinceTouch = 0;
                    }
                }
            }
            String saved = moveUnique(part, dir, name);
            kept = true;
            touch();
            return new Saved(saved, size);
        } finally {
            if (!kept) Files.deleteIfExists(part);
        }
    }

    private static String savedJson(Saved saved) {
        return "{\"name\":" + Json.str(saved.name()) + ",\"size\":" + saved.size() + "}";
    }

    private static String moveUnique(Path part, Path dir, String name) throws IOException {
        Files.createDirectories(dir);
        for (int i = 0; i < 10_000; i++) {
            Path target = dir.resolve(FileNames.withIndex(name, i)).normalize();
            if (!dir.equals(target.getParent())) throw new IOException("Refusing to write outside " + dir + ": " + target);
            try {
                Files.move(part, target); // fails if the name is taken: never overwrites
                return target.getFileName().toString();
            } catch (FileAlreadyExistsException taken) {
                // try the next "(n)"
            }
        }
        throw new IOException("No free name for " + name);
    }

    private void files(HttpExchange ex) throws IOException {
        if (!method(ex, "GET") || !phoneApi(ex)) return;
        touch();
        json(ex, 200, outboxJson());
    }

    /** [{"name":..,"size":..}] of outbox/, shared by the phone list and the PC page. */
    private String outboxJson() throws IOException {
        StringBuilder sb = new StringBuilder("[");
        for (Path p : outboxFiles()) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"name\":").append(Json.str(p.getFileName().toString()))
                    .append(",\"size\":").append(Files.size(p)).append('}');
        }
        return sb.append(']').toString();
    }

    private List<Path> outboxFiles() throws IOException {
        List<Path> list = new ArrayList<>();
        if (!Files.isDirectory(outbox)) return list;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(outbox)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && FileNames.isPlain(p.getFileName().toString())) {
                    list.add(p);
                }
            }
        }
        list.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
        return list;
    }

    private void download(HttpExchange ex) throws IOException {
        if (!method(ex, "GET")) return;
        // a plain link click: no X-Dropper header possible, SameSite=Strict cookie is the guard
        if (!phoneAuthed(ex)) {
            text(ex, 401, "Not signed in");
            return;
        }
        touch();
        String name = query(ex).get("name");
        if (!FileNames.isPlain(name)) {
            text(ex, 404, "Not found");
            return;
        }
        Path file = outbox.resolve(name).normalize();
        if (!outbox.equals(file.getParent()) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            text(ex, 404, "Not found");
            return;
        }
        long size = Files.size(file);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/octet-stream");
        h.set("Content-Disposition", "attachment; filename=\"" + name.replaceAll("[^\\x20-\\x7E]|\"", "_")
                + "\"; filename*=UTF-8''" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        ex.sendResponseHeaders(200, size == 0 ? -1 : size);
        if (size > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                Files.copy(file, out);
            }
        }
        System.out.println("Sent " + name + " to " + remote(ex));
    }

    private boolean phoneAuthed(HttpExchange ex) {
        for (String header : ex.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String pair : header.split(";")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && pair.substring(0, eq).trim().equals(COOKIE) && auth.isSessionToken(pair.substring(eq + 1).trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** API calls need the cookie and a custom header (a foreign site cannot send it without CORS). */
    private boolean phoneApi(HttpExchange ex) throws IOException {
        if (!phoneAuthed(ex)) {
            text(ex, 401, "Not signed in");
            return false;
        }
        return apiHeader(ex);
    }

    private boolean apiHeader(HttpExchange ex) throws IOException {
        if (!"1".equals(ex.getRequestHeaders().getFirst("X-Dropper"))) {
            text(ex, 403, "Forbidden");
            return false;
        }
        return true;
    }

    private void setSessionCookie(HttpExchange ex) {
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + auth.sessionToken() + "; Path=/; HttpOnly; SameSite=Strict");
    }

    // ---------------------------------------------------------------- PC side

    private void host(HttpExchange ex, String path) throws IOException {
        if (!ex.getRemoteAddress().getAddress().isLoopbackAddress() || !localHostHeader(ex)) {
            text(ex, 403, "The PC page opens only on the PC itself");
            return;
        }
        if (path.equals("/host")) {
            if (!method(ex, "GET")) return;
            if (!auth.isHostKey(query(ex).get("k"))) {
                text(ex, 403, "Open the link printed in the Dropper console");
                return;
            }
            bytes(ex, 200, "text/html; charset=utf-8", web.get("host.html"));
            return;
        }
        if (!auth.isHostKey(ex.getRequestHeaders().getFirst("X-Host-Key"))) {
            text(ex, 403, "Forbidden");
            return;
        }
        switch (path) {
            case "/host/api/state" -> {
                if (method(ex, "GET")) json(ex, 200, state());
            }
            case "/host/api/qr" -> {
                if (method(ex, "GET")) bytes(ex, 200, "image/svg+xml", Qr.svg(phoneUrl()).getBytes(StandardCharsets.UTF_8));
            }
            case "/host/api/open" -> {
                if (!method(ex, "POST")) return;
                String which = new String(readLimited(ex.getRequestBody(), 16), StandardCharsets.UTF_8).trim();
                Platform.openFolder("outbox".equals(which) ? outbox : inbox);
                touch();
                ex.sendResponseHeaders(204, -1);
            }
            case "/host/api/newpin" -> {
                if (!method(ex, "POST")) return;
                auth.newPin();
                System.out.println("New PIN: " + auth.pin());
                touch();
                ex.sendResponseHeaders(204, -1);
            }
            case "/host/api/ip" -> {
                if (!method(ex, "POST")) return;
                String wanted = new String(readLimited(ex.getRequestBody(), 64), StandardCharsets.UTF_8).trim();
                if (candidates.stream().noneMatch(c -> c.ip().equals(wanted))) {
                    text(ex, 400, "Unknown address");
                    return;
                }
                ip = wanted;
                touch();
                ex.sendResponseHeaders(204, -1);
            }
            case "/host/api/upload" -> {
                if (!method(ex, "POST")) return;
                touch();
                // the PC user is trusted: no size limit and no Mark-of-the-Web, the file is theirs
                Saved saved = receive(ex, outbox, Long.MAX_VALUE);
                if (saved == null) return;
                System.out.println("Added to outbox: " + saved.name() + " (" + saved.size() + " bytes)");
                json(ex, 201, savedJson(saved));
            }
            case "/host/api/stop" -> {
                if (!method(ex, "POST")) return;
                ex.sendResponseHeaders(204, -1);
                System.out.println("Stopped from the PC page.");
                Thread.ofPlatform().daemon().start(this::stop);
            }
            default -> text(ex, 404, "Not found");
        }
    }

    /** Defeats DNS rebinding: a foreign domain resolving to 127.0.0.1 still has its own Host header. */
    private boolean localHostHeader(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host == null) return false;
        int port = port();
        return host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port) || host.equals("[::1]:" + port);
    }

    private String state() throws IOException {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"outboxFiles\":").append(outboxJson()).append(',');
        sb.append("\"url\":").append(Json.str(phoneUrl()));
        sb.append(",\"plainUrl\":").append(Json.str(plainUrl()));
        sb.append(",\"ip\":").append(Json.str(ip));
        sb.append(",\"ips\":[");
        for (int i = 0; i < candidates.size(); i++) {
            Network.Candidate c = candidates.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"ip\":").append(Json.str(c.ip())).append(",\"adapter\":").append(Json.str(c.adapter())).append('}');
        }
        sb.append("],\"pin\":").append(Json.str(auth.pin()));
        sb.append(",\"pinLocked\":").append(auth.pinLocked());
        sb.append(",\"inbox\":").append(Json.str(inbox.toString()));
        sb.append(",\"outbox\":").append(Json.str(outbox.toString()));
        sb.append(",\"remainingSec\":").append(remainingSeconds());
        sb.append(",\"received\":[");
        synchronized (received) {
            boolean first = true;
            for (Received r : received) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":").append(Json.str(r.name())).append(",\"size\":").append(r.size())
                        .append(",\"time\":").append(Json.str(r.at().format(TIME))).append('}');
            }
        }
        return sb.append("]}").toString();
    }

    // ---------------------------------------------------------------- helpers

    private void staticFile(HttpExchange ex, String name, String type) throws IOException {
        if (method(ex, "GET")) bytes(ex, 200, type, web.get(name));
    }

    private static boolean method(HttpExchange ex, String expected) throws IOException {
        if (ex.getRequestMethod().equals(expected)) return true;
        ex.getResponseHeaders().set("Allow", expected);
        text(ex, 405, "Method not allowed");
        return false;
    }

    private static void text(HttpExchange ex, int status, String body) throws IOException {
        bytes(ex, status, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void json(HttpExchange ex, int status, String body) throws IOException {
        bytes(ex, status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void bytes(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        byte[] data = in.readNBytes(max);
        in.skip(Long.MAX_VALUE >> 1); // drain the rest, ignore it
        return data;
    }

    static Map<String, String> query(HttpExchange ex) {
        Map<String, String> map = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return map;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) map.putIfAbsent(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
        }
        return map;
    }

    private static String decode(String s) {
        if (s == null) return null;
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String remote(HttpExchange ex) {
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }
}
