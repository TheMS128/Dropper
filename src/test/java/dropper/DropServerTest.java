package dropper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Starts a real server on a free port and talks to it over HTTP like the phone and the PC page do. */
class DropServerTest {

    private static final long MAX = 1024;

    @TempDir
    Path base;

    private Auth auth;
    private DropServer server;
    private HttpClient http;
    private String root;
    private String cookie;

    @BeforeEach
    void start() throws IOException {
        auth = new Auth(new SecureRandom());
        server = new DropServer(new Config(0, base, "127.0.0.1", Duration.ofMinutes(5), MAX, false), auth);
        server.start();
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        root = "http://127.0.0.1:" + server.port();
        cookie = DropServer.COOKIE + "=" + auth.sessionToken();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    // ---------------------------------------------------------------- sign in

    @Test
    void withoutTokenRootShowsPinForm() throws Exception {
        var r = get("/", null);
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("PIN"));
    }

    @Test
    void wrongTokenShowsPinFormAndSetsNoCookie() throws Exception {
        var r = get("/?t=AAAAAAAAAAAAAAAAAAAAAA", null);
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Set-Cookie").isEmpty());
    }

    @Test
    void qrTokenSetsStrictHttpOnlyCookieAndRedirects() throws Exception {
        var r = get("/?t=" + auth.sessionToken(), null);
        assertEquals(303, r.statusCode());
        assertEquals("/", r.headers().firstValue("Location").orElseThrow());
        String setCookie = r.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(setCookie.startsWith(cookie + ";"));
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Strict"));
    }

    @Test
    void pinLoginGivesCookieAndPinIsThenReplaced() throws Exception {
        String pin = auth.pin();
        var r = post("/api/login", null, true, pin.getBytes(StandardCharsets.UTF_8), null);
        assertEquals(204, r.statusCode());
        assertTrue(r.headers().firstValue("Set-Cookie").orElseThrow().startsWith(cookie));
        assertFalse(pin.equals(auth.pin()));
    }

    @Test
    void wrongPinDoesNotBlockTheRightOne() throws Exception {
        String wrong = auth.pin().equals("000000") ? "111111" : "000000";
        assertEquals(403, post("/api/login", null, true, wrong.getBytes(StandardCharsets.UTF_8), null).statusCode());
        assertEquals(204, post("/api/login", null, true, auth.pin().getBytes(StandardCharsets.UTF_8), null).statusCode());
    }

    @Test
    void usedPinIsRejectedAndConsoleShowsTheNextOne() throws Exception {
        String first = auth.pin();
        var console = new java.io.ByteArrayOutputStream();
        var original = System.out;
        System.setOut(new java.io.PrintStream(console, true, StandardCharsets.UTF_8));
        try {
            assertEquals(204, post("/api/login", null, true, first.getBytes(StandardCharsets.UTF_8), null).statusCode());
        } finally {
            System.setOut(original);
        }
        assertTrue(console.toString(StandardCharsets.UTF_8).contains("Next PIN: " + auth.pin()),
                "the console printed the first PIN at start, it must announce the replacement");
        assertEquals(403, post("/api/login", null, true, first.getBytes(StandardCharsets.UTF_8), null).statusCode());
    }

    @Test
    void pinGuessingLocksLogin() throws Exception {
        String wrong = auth.pin().equals("000000") ? "111111" : "000000";
        for (int i = 0; i < Auth.MAX_PIN_FAILURES - 1; i++) {
            assertEquals(403, post("/api/login", null, true, wrong.getBytes(StandardCharsets.UTF_8), null).statusCode());
        }
        assertEquals(423, post("/api/login", null, true, wrong.getBytes(StandardCharsets.UTF_8), null).statusCode());
        assertEquals(423, post("/api/login", null, true, auth.pin().getBytes(StandardCharsets.UTF_8), null).statusCode());
    }

    // ---------------------------------------------------------------- upload

    @Test
    void uploadWithoutCookieIsRejected() throws Exception {
        assertEquals(401, upload(null, "a.txt", "hi").statusCode());
        assertEmptyInbox();
    }

    @Test
    void uploadWithoutApiHeaderIsRejected() throws Exception {
        var r = post("/api/upload", cookie, false, "hi".getBytes(StandardCharsets.UTF_8), "a.txt");
        assertEquals(403, r.statusCode());
        assertEmptyInbox();
    }

    @Test
    void uploadStoresFileWithSameBytes() throws Exception {
        byte[] data = new byte[700];
        new SecureRandom().nextBytes(data);
        var r = post("/api/upload", cookie, true, data, "Фото 1.jpg");
        assertEquals(201, r.statusCode());
        assertTrue(r.body().contains("\"name\":\"Фото 1.jpg\""));
        assertArrayEquals(data, Files.readAllBytes(server.inbox().resolve("Фото 1.jpg")));
    }

    @Test
    void pathTraversalStaysInInbox() throws Exception {
        assertEquals(201, upload(cookie, "..\\..\\evil.txt", "x").statusCode());
        assertEquals(201, upload(cookie, "../../evil2.txt", "x").statusCode());
        assertTrue(Files.exists(server.inbox().resolve("evil.txt")));
        assertTrue(Files.exists(server.inbox().resolve("evil2.txt")));
        assertFalse(Files.exists(base.resolve("evil.txt")));
        assertFalse(Files.exists(base.getParent().resolve("evil.txt")));
    }

    @Test
    void sameNameIsNeverOverwritten() throws Exception {
        assertEquals(201, upload(cookie, "a.txt", "first").statusCode());
        assertEquals(201, upload(cookie, "a.txt", "second").statusCode());
        assertEquals(201, upload(cookie, "A.TXT", "third").statusCode());
        assertEquals("first", Files.readString(server.inbox().resolve("a.txt")));
        assertEquals("second", Files.readString(server.inbox().resolve("a (1).txt")));
        assertTrue(Files.exists(server.inbox().resolve("A (2).TXT")) || Files.exists(server.inbox().resolve("A.TXT")),
                "case-insensitive FS gives A (2).TXT, case-sensitive keeps A.TXT");
    }

    @Test
    void tooLargeUploadIsRefusedAndLeavesNothing() throws Exception {
        var r = post("/api/upload", cookie, true, new byte[(int) MAX + 1], "big.bin");
        assertEquals(413, r.statusCode());
        assertEmptyInbox();
    }

    @Test
    void uploadIsMarkedAsFromInternetOnWindows() throws Exception {
        assumeTrue(Platform.WINDOWS, "NTFS streams exist only on Windows");
        assertEquals(201, upload(cookie, "setup.exe", "MZ").statusCode());
        try (InputStream in = new FileInputStream(server.inbox().resolve("setup.exe") + ":Zone.Identifier")) {
            assertTrue(new String(in.readAllBytes(), StandardCharsets.US_ASCII).contains("ZoneId=3"));
        }
    }

    // ---------------------------------------------------------------- download

    @Test
    void outboxIsListedAndDownloadable() throws Exception {
        Files.writeString(server.outbox().resolve("для телефона.txt"), "hello");
        var list = http.send(HttpRequest.newBuilder(URI.create(root + "/api/files"))
                .header("Cookie", cookie).header("X-Dropper", "1").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, list.statusCode());
        assertTrue(list.body().contains("для телефона.txt"));

        var file = get("/api/download?name=" + URLEncoder.encode("для телефона.txt", StandardCharsets.UTF_8), cookie);
        assertEquals(200, file.statusCode());
        assertEquals("hello", file.body());
        assertTrue(file.headers().firstValue("Content-Disposition").orElseThrow().startsWith("attachment"));
    }

    @Test
    void downloadCannotLeaveOutbox() throws Exception {
        Files.writeString(base.resolve("secret.txt"), "secret");
        assertEquals(404, get("/api/download?name=..%2Fsecret.txt", cookie).statusCode());
        assertEquals(404, get("/api/download?name=..%5Csecret.txt", cookie).statusCode());
        assertEquals(404, get("/api/download?name=" + URLEncoder.encode(base.resolve("secret.txt").toString(), StandardCharsets.UTF_8), cookie).statusCode());
    }

    @Test
    void downloadNeedsCookie() throws Exception {
        Files.writeString(server.outbox().resolve("x.txt"), "x");
        assertEquals(401, get("/api/download?name=x.txt", null).statusCode());
    }

    // ---------------------------------------------------------------- PC page

    @Test
    void hostPageNeedsKey() throws Exception {
        assertEquals(403, get("/host", null).statusCode());
        assertEquals(403, get("/host?k=" + auth.sessionToken(), null).statusCode());
        assertEquals(200, get("/host?k=" + auth.hostKey(), null).statusCode());
    }

    @Test
    void hostApiNeedsKeyHeader() throws Exception {
        assertEquals(403, get("/host/api/state", null).statusCode());
        var ok = http.send(HttpRequest.newBuilder(URI.create(root + "/host/api/state"))
                .header("X-Host-Key", auth.hostKey()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ok.statusCode());
        assertTrue(ok.body().contains("\"pin\":\"" + auth.pin() + "\""));
    }

    @Test
    void hostRejectsForeignHostHeader() throws Exception {
        // DNS rebinding: evil.example resolves to 127.0.0.1, the browser still sends its own Host
        assertTrue(rawStatusLine("GET /host?k=" + auth.hostKey(), "evil.example:" + server.port()).contains(" 403 "));
        assertTrue(rawStatusLine("GET /host?k=" + auth.hostKey(), "localhost:" + server.port()).contains(" 200 "));
    }

    @Test
    void qrIsSvg() throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(root + "/host/api/qr"))
                .header("X-Host-Key", auth.hostKey()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertTrue(r.body().startsWith("<svg"));
    }

    @Test
    void stopFromPcPage() throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(root + "/host/api/stop"))
                .header("X-Host-Key", auth.hostKey()).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, r.statusCode());
        for (int i = 0; i < 50 && !server.isStopped(); i++) Thread.sleep(50);
        assertTrue(server.isStopped());
    }

    // ---------------------------------------------------------------- PC -> outbox

    @Test
    void pcPageUploadGoesToOutboxAndPhoneSeesIt() throws Exception {
        var r = hostUpload(auth.hostKey(), "для телефона.pdf", "pdf");
        assertEquals(201, r.statusCode());
        assertEquals("pdf", Files.readString(server.outbox().resolve("для телефона.pdf")));

        var list = http.send(HttpRequest.newBuilder(URI.create(root + "/api/files"))
                .header("Cookie", cookie).header("X-Dropper", "1").build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(list.body().contains("для телефона.pdf"));
        assertTrue(hostState().contains("\"outboxFiles\":[{\"name\":\"для телефона.pdf\""));
    }

    @Test
    void pcPageUploadNeverOverwritesAndStaysInOutbox() throws Exception {
        assertEquals(201, hostUpload(auth.hostKey(), "a.txt", "first").statusCode());
        var second = hostUpload(auth.hostKey(), "..\\..\\a.txt", "second");
        assertEquals(201, second.statusCode());
        assertTrue(second.body().contains("a (1).txt"));
        assertEquals("first", Files.readString(server.outbox().resolve("a.txt")));
        assertEquals("second", Files.readString(server.outbox().resolve("a (1).txt")));
        assertFalse(Files.exists(base.resolve("a.txt")));
    }

    @Test
    void pcPageUploadIgnoresPhoneSizeLimit() throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(root + "/host/api/upload"))
                .header("X-Host-Key", auth.hostKey()).header("X-File-Name", "big.bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[(int) MAX * 3])).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(201, r.statusCode());
        assertEquals(MAX * 3, Files.size(server.outbox().resolve("big.bin")));
    }

    @Test
    void pcPageUploadNeedsHostKey() throws Exception {
        assertEquals(403, hostUpload(null, "x.txt", "x").statusCode());
        assertEquals(403, hostUpload(auth.sessionToken(), "x.txt", "x").statusCode());
        try (Stream<Path> files = Files.list(server.outbox())) {
            assertEquals(0, files.count());
        }
    }

    // ---------------------------------------------------------------- folders on stop

    @Test
    void stopRemovesFoldersItCreatedWhenEmpty() throws Exception {
        Path fresh = base.resolve("fresh");
        DropServer s = new DropServer(new Config(0, fresh, "127.0.0.1", Duration.ofMinutes(5), MAX, false), auth);
        s.start();
        assertTrue(Files.isDirectory(fresh.resolve("inbox")));
        s.stop();
        assertFalse(Files.exists(fresh), "nothing was received, so nothing should remain");
    }

    @Test
    void stopKeepsReceivedFilesAndRemovesTheRest() throws Exception {
        Path fresh = base.resolve("fresh");
        DropServer s = new DropServer(new Config(0, fresh, "127.0.0.1", Duration.ofMinutes(5), MAX, false), auth);
        s.start();
        try {
            var r = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + "/api/upload"))
                    .header("Cookie", cookie).header("X-Dropper", "1").header("X-File-Name", "photo.jpg")
                    .POST(HttpRequest.BodyPublishers.ofString("jpg")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, r.statusCode());
        } finally {
            s.stop();
        }
        assertEquals("jpg", Files.readString(fresh.resolve("inbox").resolve("photo.jpg")));
        assertFalse(Files.exists(fresh.resolve("outbox")), "empty outbox is removed");
        assertFalse(Files.exists(fresh.resolve(".partial")), "partial folder is removed");
    }

    @Test
    void stopKeepsFolderThatExistedBefore() throws Exception {
        server.stop(); // base is a @TempDir: it existed before the server started
        assertTrue(Files.isDirectory(base));
        assertFalse(Files.exists(server.inbox()));
        assertFalse(Files.exists(server.outbox()));
    }

    @Test
    void stopKeepsNonEmptyOutbox() throws Exception {
        assertEquals(201, hostUpload(auth.hostKey(), "keep.txt", "k").statusCode());
        server.stop();
        assertTrue(Files.exists(server.outbox().resolve("keep.txt")));
    }

    @Test
    void busyPortCreatesNoFolders() throws Exception {
        Path fresh = base.resolve("busy");
        DropServer s = new DropServer(new Config(server.port(), fresh, "127.0.0.1", Duration.ofMinutes(5), MAX, false), auth);
        assertThrows(java.net.BindException.class, s::start);
        assertFalse(Files.exists(fresh));
    }

    @Test
    void securityHeadersOnEveryResponse() throws Exception {
        var r = get("/", null);
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals("DENY", r.headers().firstValue("X-Frame-Options").orElseThrow());
        assertTrue(r.headers().firstValue("Content-Security-Policy").orElseThrow().contains("default-src 'self'"));
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> get(String path, String cookieHeader) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(root + path));
        if (cookieHeader != null) b.header("Cookie", cookieHeader);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> hostUpload(String hostKey, String name, String text) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(root + "/host/api/upload"))
                .header("X-File-Name", URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"))
                .POST(HttpRequest.BodyPublishers.ofString(text));
        if (hostKey != null) b.header("X-Host-Key", hostKey);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String hostState() throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(root + "/host/api/state"))
                .header("X-Host-Key", auth.hostKey()).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private HttpResponse<String> upload(String cookieHeader, String name, String text) throws Exception {
        return post("/api/upload", cookieHeader, true, text.getBytes(StandardCharsets.UTF_8), name);
    }

    private HttpResponse<String> post(String path, String cookieHeader, boolean apiHeader, byte[] body, String fileName)
            throws Exception {
        var b = HttpRequest.newBuilder(URI.create(root + path)).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (cookieHeader != null) b.header("Cookie", cookieHeader);
        if (apiHeader) b.header("X-Dropper", "1");
        if (fileName != null) b.header("X-File-Name", URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** java.net.http refuses to set Host, so this goes over a plain socket. */
    private String rawStatusLine(String requestLine, String host) throws IOException {
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            OutputStream out = s.getOutputStream();
            out.write((requestLine + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            String response = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return response.lines().findFirst().orElse("");
        }
    }

    private void assertEmptyInbox() throws IOException {
        try (Stream<Path> files = Files.list(server.inbox())) {
            assertEquals(List.of(), files.toList());
        }
        try (Stream<Path> parts = Files.list(base.resolve(".partial"))) {
            assertEquals(0, parts.count(), "partial uploads must be cleaned up");
        }
    }
}
