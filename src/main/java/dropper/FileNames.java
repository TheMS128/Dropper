package dropper;

import java.util.Locale;
import java.util.Set;

/** Turns a name sent by the phone into a safe single file name for Windows (and other systems). */
public final class FileNames {

    static final int MAX_LENGTH = 200;
    private static final String FORBIDDEN = "<>:\"/\\|?*";
    private static final Set<String> RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private FileNames() {
    }

    public static String sanitize(String raw) {
        if (raw == null) return "file";
        // Only the last path segment: "..\..\Windows\x.dll" -> "x.dll"
        int cut = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String s = raw.substring(cut + 1);

        StringBuilder sb = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> {
            if (isBidiControl(cp)) return;      // "photo‮gpj.exe" would look like "photoexe.jpg"
            if (cp < 0x20 || cp == 0x7F || FORBIDDEN.indexOf(cp) >= 0) {
                sb.append('_');
            } else {
                sb.appendCodePoint(cp);
            }
        });
        s = sb.toString().strip();
        // Windows silently drops trailing dots and spaces: "evil.exe." -> "evil.exe"
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == ' ')) end--;
        s = s.substring(0, end);

        if (s.isEmpty()) return "file";

        int dot = s.indexOf('.');
        String stem = (dot < 0 ? s : s.substring(0, dot)).strip().toUpperCase(Locale.ROOT);
        if (RESERVED.contains(stem)) s = "_" + s;

        return truncate(s);
    }

    /** "a.txt", 0 -> "a.txt"; "a.txt", 2 -> "a (2).txt". */
    public static String withIndex(String name, int index) {
        if (index == 0) return name;
        int dot = name.lastIndexOf('.');
        if (dot <= 0) return name + " (" + index + ")";
        return name.substring(0, dot) + " (" + index + ")" + name.substring(dot);
    }

    /** True for a name that could have come out of {@link #sanitize} and points at nothing else. */
    public static boolean isPlain(String name) {
        return name != null && !name.isEmpty() && name.equals(sanitize(name));
    }

    private static boolean isBidiControl(int cp) {
        return cp == 0x200E || cp == 0x200F || cp == 0x061C
                || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x2066 && cp <= 0x2069);
    }

    private static String truncate(String s) {
        if (s.length() <= MAX_LENGTH) return s;
        int dot = s.lastIndexOf('.');
        String ext = (dot > 0 && s.length() - dot <= 20) ? s.substring(dot) : "";
        int keep = MAX_LENGTH - ext.length();
        // do not cut a surrogate pair in half
        if (Character.isHighSurrogate(s.charAt(keep - 1))) keep--;
        return s.substring(0, keep) + ext;
    }
}
