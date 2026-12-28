package io.github.solomag.pspdb.proto;

import java.io.IOException;

/** Everything that can go wrong with the PSP, with a kind the UI turns into words. */
public final class PspException extends IOException {
    public enum Kind {
        BAD_ADDRESS, UNKNOWN_NAME, NO_NETWORK, REFUSED, UNREACHABLE,
        /** The port is open but nobody answers: the plugin serves one client at a time. */
        NO_ANSWER,
        NOT_PSPDB, OLD_PLUGIN, LINK_LOST, TIMEOUT, CANCELLED,
        /** password= in the PSP's pspdb.ini: none was given, or not that one. */
        PASSWORD_NEEDED, PASSWORD_WRONG,
        /** Refusals of the plugin; the link stays usable. */
        BUSY, STORAGE, PROTECTED, REMOTE, PATH_TOO_LONG,
        /** The PSP ended a file early: it could not read its card. The link stays usable. */
        SHORT_FILE,
        /** The phone's side of a transfer failed (no space, source file gone). */
        LOCAL_IO,
        USB_NOT_FOUND, USB_PERMISSION, USB_OPEN
    }

    public final Kind kind;
    /** The PSP's error code for REMOTE. */
    public final int code;

    public PspException(Kind kind, String detail) {
        this(kind, detail, 0, null);
    }

    public PspException(Kind kind, String detail, Throwable cause) {
        this(kind, detail, 0, cause);
    }

    public PspException(Kind kind, String detail, int code, Throwable cause) {
        super(detail, cause);
        this.kind = kind;
        this.code = code;
    }

    /** The PSP answered and refused: the connection itself is fine. */
    public boolean isRefusal() {
        return kind == Kind.BUSY || kind == Kind.STORAGE || kind == Kind.PROTECTED
                || kind == Kind.REMOTE || kind == Kind.PATH_TOO_LONG || kind == Kind.SHORT_FILE;
    }
}
