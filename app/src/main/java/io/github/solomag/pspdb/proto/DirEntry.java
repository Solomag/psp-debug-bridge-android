package io.github.solomag.pspdb.proto;

/** One line of a folder listing. */
public final class DirEntry {
    public final boolean dir;
    public final long size;
    public final String name;
    /** The name is not UTF-8: it cannot be sent back, so the entry can only be shown. */
    public final boolean badName;

    public DirEntry(boolean dir, long size, String name, boolean badName) {
        this.dir = dir;
        this.size = size;
        this.name = name;
        this.badName = badName;
    }
}
