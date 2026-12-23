package io.github.solomag.pspdb.proto;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** "192.168.0.156", "psp.lan" or either with ":port". */
public final class Address {
    public static final int TCP_PORT = 5560;
    private static final Pattern FORM = Pattern.compile("([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\\d{1,5}))?");
    private static final Pattern NUMERIC = Pattern.compile("[0-9.]+");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");

    public final String host;
    public final int port;

    public Address(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public static Address parse(String text) throws PspException {
        Matcher m = FORM.matcher(text.trim());
        if (!m.matches()) throw bad(text);
        String host = m.group(1);
        int port = m.group(2) == null ? TCP_PORT : Integer.parseInt(m.group(2));
        if (port < 1 || port > 65535) throw bad(text);
        if (NUMERIC.matcher(host).matches()) {      // digits and dots: a full IPv4 address or a typo
            Matcher ip = IPV4.matcher(host);
            if (!ip.matches()) throw bad(text);
            for (int i = 1; i <= 4; i++) if (Integer.parseInt(ip.group(i)) > 255) throw bad(text);
        }
        return new Address(host, port);
    }

    private static PspException bad(String text) {
        return new PspException(PspException.Kind.BAD_ADDRESS, text);
    }

    @Override public String toString() {
        return port == TCP_PORT ? host : host + ":" + port;
    }
}
