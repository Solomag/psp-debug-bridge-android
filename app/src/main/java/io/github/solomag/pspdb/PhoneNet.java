package io.github.solomag.pspdb;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import io.github.solomag.pspdb.proto.Net;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

/** Sockets on the network that has the target's subnet, even when the phone prefers mobile data. */
final class PhoneNet implements Net {
    private final ConnectivityManager manager;

    PhoneNet(Context context) {
        manager = context.getSystemService(ConnectivityManager.class);
    }

    @SuppressWarnings("deprecation")    // the replacement is a callback; a look at this moment is what is needed
    private Network networkOf(InetAddress target) {
        if (!(target instanceof Inet4Address)) return null;
        for (Network n : manager.getAllNetworks()) {
            LinkProperties p = manager.getLinkProperties(n);
            if (p == null) continue;
            for (LinkAddress a : p.getLinkAddresses())
                if (a.getAddress() instanceof Inet4Address && sameSubnet(a.getAddress(), target, a.getPrefixLength())) return n;
        }
        return null;        // the phone's own hotspot, a VPN: the default routes know better
    }

    private static boolean sameSubnet(InetAddress a, InetAddress b, int prefix) {
        if (prefix <= 0 || prefix >= 32) return false;
        int differ = ByteBuffer.wrap(a.getAddress()).getInt() ^ ByteBuffer.wrap(b.getAddress()).getInt();
        return differ >>> (32 - prefix) == 0;
    }

    /** A name like "psp.lan" is known to the router, not to the mobile network that may be the default one. */
    @SuppressWarnings("deprecation")
    @Override public InetAddress resolve(String host) throws IOException {
        if (InetAddresses.isNumericAddress(host)) return InetAddresses.parseNumericAddress(host);
        for (Network n : manager.getAllNetworks()) {
            NetworkCapabilities c = manager.getNetworkCapabilities(n);
            if (c == null || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
            try {
                return n.getByName(host);
            } catch (IOException ignored) {
                // the next network may know it
            }
        }
        return InetAddress.getByName(host);
    }

    @Override public Socket socketFor(InetAddress target) {
        Network n = networkOf(target);
        Socket s = new Socket();
        if (n == null) return s;
        try {
            n.bindSocket(s);
            return s;
        } catch (IOException e) {       // a VPN that allows no way around it; its own routes may still lead there
            return new Socket();
        }
    }

    @Override public void bind(DatagramSocket socket, InetAddress target) {
        Network n = networkOf(target);
        if (n == null) return;
        try {
            n.bindSocket(socket);
        } catch (IOException ignored) {
            // as above: go on without
        }
    }
}
