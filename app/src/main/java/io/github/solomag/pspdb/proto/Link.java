package io.github.solomag.pspdb.proto;

import java.io.IOException;

/** One byte stream each way to the plugin. Used by one thread; only {@link #abort} may come from another. */
public interface Link {
    void send(byte[] data, int off, int len) throws IOException;

    /** Fills the range or throws; TIMEOUT when nothing arrives for the read timeout. */
    void readFully(byte[] buf, int off, int len) throws IOException;

    void setReadTimeout(int ms) throws IOException;

    /** The PSP drops a client that is silent for this long; 0 = never. */
    int idleLimitMs();

    /** An upload goes in pieces of this size, each acknowledged by the PSP. */
    int putWindow();

    /** How much of an upload may be on the way without an acknowledgement. */
    int putAhead();

    /** Makes a blocked call fail soon. Any thread. */
    void abort();

    void close();
}
