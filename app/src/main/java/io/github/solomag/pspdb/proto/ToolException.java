package io.github.solomag.pspdb.proto;

import java.io.IOException;

/** A tool (saves, plugins, scan, recording) cannot go on; the UI turns the code into words. */
public final class ToolException extends IOException {
    public enum Code {
        /** The plugin has no command for this. */
        OLD_PLUGIN,
        NOT_XMB, PATH_TOO_LONG, BAD_NAME, NOT_FOUND, CANCELLED, LOCAL_IO,
        /** The PSP refused a file operation; arg says which. */
        PSP_FILE,
        SAVE_DAMAGED, SAVE_CHANGED, SAVE_NOT_SENT, RESTORE_CUT, VERIFY,
        PLUGIN_PENDING, PLUGIN_LIST_NOT_WRITTEN, PLUGIN_NOT_PRX, PLUGIN_DUPLICATE, PLUGIN_OURS, PLUGIN_NO_PSPDB,
        PLUGIN_NO_PREVIOUS, PLUGIN_BAD_PATH,
        SCAN_VALUE, SCAN_NO_MEMORY, PHONE_NO_MEMORY, SCAN_GAME_CHANGED, SCAN_REFUSED, SCAN_NOT_FROZEN, SCAN_FROZEN_FULL, CHEAT_NO_GAME, CHEAT_BACKUP,
        MACRO_BUSY, MACRO_EMPTY, MACRO_TOO_LONG, MACRO_BAD
    }

    public final Code code;
    public final String arg;

    public ToolException(Code code) {
        this(code, "", null);
    }

    public ToolException(Code code, String arg) {
        this(code, arg, null);
    }

    public ToolException(Code code, String arg, Throwable cause) {
        super(code + (arg.isEmpty() ? "" : ": " + arg), cause);
        this.code = code;
        this.arg = arg;
    }
}
