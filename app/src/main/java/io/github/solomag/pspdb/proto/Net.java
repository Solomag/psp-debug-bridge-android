package io.github.solomag.pspdb.proto;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;

/**
 * Where sockets come from. On a phone the default network may be mobile data while the PSP is on
 * Wi-Fi, so the app binds them to the network that has the PSP's subnet.
 */
public interface Net {
    InetAddress resolve(String host) throws IOException;

    Socket socketFor(InetAddress target) throws IOException;

    void bind(DatagramSocket socket, InetAddress target) throws IOException;

    Net DEFAULT = new Net() {
        @Override public InetAddress resolve(String host) throws IOException {
            return InetAddress.getByName(host);
        }

        @Override public Socket socketFor(InetAddress target) {
            return new Socket();
        }

        @Override public void bind(DatagramSocket socket, InetAddress target) {
        }
    };
}
