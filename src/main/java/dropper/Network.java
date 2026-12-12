package dropper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Finds LAN addresses the phone can reach. */
final class Network {

    record Candidate(String ip, String adapter, int score) {
    }

    private static final String[] VIRTUAL_HINTS = {
        "virtualbox", "vmware", "hyper-v", "vethernet", "wsl", "docker", "tap-", "tun", "vpn",
        "zerotier", "tailscale", "hamachi", "radmin", "wireguard"
    };

    private Network() {
    }

    /** Private IPv4 addresses of active adapters, the likely Wi-Fi/Ethernet one first. */
    static List<Candidate> lanCandidates() {
        List<Candidate> result = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual() || ni.isPointToPoint()) continue;
                String label = ni.getDisplayName() == null ? ni.getName() : ni.getDisplayName();
                String lower = (ni.getName() + " " + label).toLowerCase(Locale.ROOT);
                boolean virtual = false;
                for (String hint : VIRTUAL_HINTS) {
                    if (lower.contains(hint)) { virtual = true; break; }
                }
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || !addr.isSiteLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    int score = (virtual ? 0 : 100) + (ip.startsWith("192.168.") ? 10 : 0);
                    result.add(new Candidate(ip, label, score));
                }
            }
        } catch (SocketException e) {
            System.err.println("Could not list network adapters: " + e.getMessage());
        }
        result.sort(Comparator.comparingInt(Candidate::score).reversed());
        return result;
    }
}
