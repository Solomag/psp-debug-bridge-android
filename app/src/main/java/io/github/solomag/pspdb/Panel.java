package io.github.solomag.pspdb;

import android.view.View;

/** One tab of a connected PSP. */
interface Panel {
    View view();

    /** Shown and in the foreground; called again after each return. */
    void open();

    void shut();

    /** The back key: true when the panel used it. */
    boolean back();
}
