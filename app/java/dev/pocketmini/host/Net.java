package dev.pocketmini.host;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 局域网地址工具。 */
public final class Net {
    private Net() {}

    public static List<String> ips() {
        List<String> wifi = new ArrayList<>();
        List<String> other = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName() == null ? "" : ni.getName();
                if (n.startsWith("rmnet") || n.startsWith("tun") || n.startsWith("dummy") || n.startsWith("p2p")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null) continue;
                    if (n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap")) wifi.add(ip);
                    else other.add(ip);
                }
            }
        } catch (Throwable ignored) {
        }
        wifi.addAll(other);
        if (wifi.isEmpty()) wifi.add("127.0.0.1");
        return wifi;
    }

    public static String firstIp() {
        List<String> all = ips();
        return all.isEmpty() ? "127.0.0.1" : all.get(0);
    }
}
