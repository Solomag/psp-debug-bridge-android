package io.github.solomag.pspdb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbRequest;
import io.github.solomag.pspdb.proto.PspException;
import io.github.solomag.pspdb.proto.UsbStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeoutException;

/** The plugin's USB device (054C:01CE) through the USB Host API. */
final class UsbPipe implements UsbStream.Pipe {
    static final int VENDOR = 0x054C, PRODUCT = 0x01CE;

    private final UsbDeviceConnection connection;
    private final UsbInterface face;
    private final UsbEndpoint out;
    private final UsbRequest request = new UsbRequest();
    private ByteBuffer buffer;
    private boolean pending;
    private boolean closed;

    static UsbDevice find(UsbManager manager) {
        for (UsbDevice d : manager.getDeviceList().values()) if (isPsp(d)) return d;
        return null;
    }

    static boolean isPsp(UsbDevice d) {
        return d != null && d.getVendorId() == VENDOR && d.getProductId() == PRODUCT;
    }

    static UsbPipe open(UsbManager manager) throws PspException {
        UsbDevice d = find(manager);
        if (d == null) throw new PspException(PspException.Kind.USB_NOT_FOUND, "no 054C:01CE");
        if (!manager.hasPermission(d)) throw new PspException(PspException.Kind.USB_PERMISSION, "no permission");
        UsbDeviceConnection c = manager.openDevice(d);
        if (c == null) throw new PspException(PspException.Kind.USB_OPEN, "openDevice");
        UsbEndpoint in = null, out = null;
        UsbInterface face = d.getInterfaceCount() > 0 ? d.getInterface(0) : null;
        for (int i = 0; face != null && i < face.getEndpointCount(); i++) {
            UsbEndpoint e = face.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e;
            else out = e;
        }
        if (in == null || out == null || !c.claimInterface(face, true)) {
            c.close();
            throw new PspException(PspException.Kind.USB_OPEN, "claimInterface");
        }
        UsbPipe p = new UsbPipe(c, face, out);
        if (!p.request.initialize(c, in)) {
            p.close();
            throw new PspException(PspException.Kind.USB_OPEN, "initialize");
        }
        return p;
    }

    private UsbPipe(UsbDeviceConnection connection, UsbInterface face, UsbEndpoint out) {
        this.connection = connection;
        this.face = face;
        this.out = out;
    }

    private static PspException lost(String what) {
        return new PspException(PspException.Kind.LINK_LOST, "USB " + what);
    }

    @Override public void control(int req, int value) throws IOException {
        if (connection.controlTransfer(0x41, req, value, 0, null, 0, 2000) < 0) throw lost("control");
    }

    @Override public void write(byte[] data, int off, int len) throws IOException {
        if (connection.bulkTransfer(out, data, off, len, 10_000) != len) throw lost("write");
    }

    /** A request stays queued over a timeout, so nothing that arrives late is lost (bulkTransfer would drop it). */
    @Override public int read(byte[] buf, int timeoutMs) throws IOException {
        if (!pending) {
            if (buffer == null) buffer = ByteBuffer.allocateDirect(buf.length);
            buffer.clear();
            if (!request.queue(buffer)) throw lost("read");
            pending = true;
        }
        UsbRequest done;
        try {
            done = connection.requestWait(timeoutMs);
        } catch (TimeoutException e) {
            return -1;
        }
        pending = false;
        if (done == null || buffer.position() == 0) throw lost("read");     // the plugin sends no empty transfers
        buffer.flip();
        int n = buffer.remaining();
        buffer.get(buf, 0, n);
        return n;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (pending) request.cancel();
        request.close();
        connection.releaseInterface(face);
        connection.close();
    }
}
