package io.github.solomag.pspdb;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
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

    @Override public Socket socketFor(InetAddress target) throws IOException {
        Socket s = new Socket();
        Network n = networkOf(target);
        if (n != null) n.bindSocket(s);
        return s;
    }

    @Override public void bind(DatagramSocket socket, InetAddress target) throws IOException {
        Network n = networkOf(target);
        if (n != null) n.bindSocket(socket);
    }
}
