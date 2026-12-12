package dropper;

import java.net.BindException;
import java.security.SecureRandom;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Config cfg;
        try {
            cfg = Config.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.print(Config.USAGE);
            System.exit(2);
            return;
        }
        if (cfg == null) {
            System.out.print(Config.USAGE);
            return;
        }

        Auth auth = new Auth(new SecureRandom());
        DropServer server = new DropServer(cfg, auth);
        try {
            server.start();
        } catch (BindException e) {
            System.err.println("Port " + cfg.port() + " is busy. Is Dropper already running? Try --port 0");
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));

        // Console text is English on purpose: it shows correctly under any console code page.
        System.out.println("Dropper is running.");
        System.out.println();
        System.out.println("  PC page (QR code):  " + server.hostUrl());
        System.out.println("  Phone, no camera:   open " + server.plainUrl() + " and enter PIN " + auth.pin()
                + " (one-time: after each sign-in the new one is printed here and shown on the PC page)");
        System.out.println("  Received files:     " + server.inbox());
        System.out.println("  Files for phone:    " + server.outbox());
        if (server.candidates().isEmpty()) {
            System.out.println();
            System.out.println("  WARNING: no LAN address found. Connect to Wi-Fi or turn on Mobile hotspot.");
        } else if (server.candidates().size() > 1) {
            System.out.println("  Other addresses:    choose on the PC page if the phone cannot connect");
        }
        System.out.println();
        System.out.println("Windows may ask about the firewall: allow PRIVATE networks only.");
        System.out.println("Press Ctrl+C to stop.");

        if (cfg.openBrowser()) Platform.openUrl(server.hostUrl());
        server.awaitStop();
        System.exit(0);
    }
}
