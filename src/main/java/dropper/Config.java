package dropper;

import java.nio.file.Path;
import java.time.Duration;

/** Command line settings. */
public record Config(
        int port,
        Path baseDir,
        String preferredIp,
        Duration idleTimeout,
        long maxUploadBytes,
        boolean openBrowser) {

    public static final String USAGE = """
            Usage: dropper [options]
              --port N          TCP port (default 8765, 0 = any free port)
              --dir PATH        folder for inbox/ and outbox/ (default: ~/Dropper)
              --ip ADDRESS      LAN address to put into the QR code (default: auto)
              --timeout MIN     stop after MIN minutes without activity (default 30, 0 = never)
              --max-size MB     largest accepted file in megabytes (default 4096)
              --no-browser      do not open the PC page in the browser
              --help            show this text
            """;

    public static Config defaults() {
        return new Config(8765, Path.of(System.getProperty("user.home"), "Dropper"), null,
                Duration.ofMinutes(30), 4096L * 1024 * 1024, true);
    }

    /** Returns {@code null} when help was requested. */
    public static Config parse(String[] args) {
        Config c = defaults();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--help", "-h", "/?" -> { return null; }
                case "--no-browser" -> c = new Config(c.port, c.baseDir, c.preferredIp, c.idleTimeout, c.maxUploadBytes, false);
                case "--port" -> {
                    int p = intArg(args, ++i, a);
                    if (p < 0 || p > 65535) throw new IllegalArgumentException("--port must be 0..65535");
                    c = new Config(p, c.baseDir, c.preferredIp, c.idleTimeout, c.maxUploadBytes, c.openBrowser);
                }
                case "--dir" -> c = new Config(c.port, Path.of(strArg(args, ++i, a)), c.preferredIp, c.idleTimeout, c.maxUploadBytes, c.openBrowser);
                case "--ip" -> c = new Config(c.port, c.baseDir, strArg(args, ++i, a), c.idleTimeout, c.maxUploadBytes, c.openBrowser);
                case "--timeout" -> {
                    int m = intArg(args, ++i, a);
                    if (m < 0) throw new IllegalArgumentException("--timeout must be >= 0");
                    c = new Config(c.port, c.baseDir, c.preferredIp, Duration.ofMinutes(m), c.maxUploadBytes, c.openBrowser);
                }
                case "--max-size" -> {
                    int mb = intArg(args, ++i, a);
                    if (mb <= 0) throw new IllegalArgumentException("--max-size must be > 0");
                    c = new Config(c.port, c.baseDir, c.preferredIp, c.idleTimeout, mb * 1024L * 1024, c.openBrowser);
                }
                default -> throw new IllegalArgumentException("Unknown option: " + a);
            }
        }
        return c;
    }

    private static String strArg(String[] args, int i, String name) {
        if (i >= args.length) throw new IllegalArgumentException(name + " needs a value");
        return args[i];
    }

    private static int intArg(String[] args, int i, String name) {
        try {
            return Integer.parseInt(strArg(args, i, name));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " needs a number");
        }
    }
}
