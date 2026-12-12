package dropper;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** OS-specific bits: Mark-of-the-Web, opening a folder or the browser. */
final class Platform {

    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private Platform() {
    }

    /**
     * Marks a received file as "downloaded from the internet" (NTFS stream Zone.Identifier, ZoneId=3).
     * Windows then shows the SmartScreen warning before running it and Office opens it in Protected View.
     * Does nothing outside Windows or on file systems without streams (FAT32, exFAT).
     */
    static boolean markOfTheWeb(Path file) {
        if (!WINDOWS) return false;
        // java.nio.file.Path rejects ':', java.io accepts the "file:stream" syntax
        try (FileOutputStream out = new FileOutputStream(file.toAbsolutePath() + ":Zone.Identifier")) {
            out.write("[ZoneTransfer]\r\nZoneId=3\r\n".getBytes(StandardCharsets.US_ASCII));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static void openFolder(Path dir) {
        if (!Files.isDirectory(dir)) return;
        String target = dir.toAbsolutePath().toString();
        start(WINDOWS ? new String[] {"explorer.exe", target} : new String[] {opener(), target});
    }

    static void openUrl(String url) {
        start(WINDOWS ? new String[] {"rundll32.exe", "url.dll,FileProtocolHandler", url} : new String[] {opener(), url});
    }

    private static String opener() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac") ? "open" : "xdg-open";
    }

    private static void start(String[] command) {
        try {
            new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            System.err.println("Could not run " + command[0] + ": " + e.getMessage());
        }
    }
}
