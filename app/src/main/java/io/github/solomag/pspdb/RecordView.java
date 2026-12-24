package io.github.solomag.pspdb;

import android.view.View;
import io.github.solomag.pspdb.proto.Macro;
import io.github.solomag.pspdb.proto.PspFiles;
import io.github.solomag.pspdb.proto.ToolException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Records what is pressed on the PSP and plays it again; the recordings are kept on the phone. */
final class RecordView implements ToolsPanel.Tool {
    private final ToolsPanel tools;
    private final MainActivity host;
    private final ToolsPanel.Screen screen;
    private int shown;          // counts the notes, so that a late one does not undo a newer state

    RecordView(ToolsPanel tools) {
        this.tools = tools;
        host = tools.host;
        screen = tools.new Screen(R.string.recording);
        screen.buttons(new int[]{R.string.record, R.string.stop_save, R.string.stop}, this::record, this::save, this::stop);
    }

    @Override public View view() {
        return screen.root;
    }

    @Override public void open() {
        render();
        tools.job(R.string.recording, false, 0, (c, busy) -> Macro.state(c), this::state, null);
    }

    private void state(int s) {
        shown++;
        screen.note(host.getString(s == Macro.RECORDING ? R.string.is_recording : s == Macro.PLAYING ? R.string.is_playing
                : R.string.record_how), s != Macro.IDLE);
    }

    private File folder() {
        return tools.folder("recordings");
    }

    private void render() {
        String[] names = folder().list((d, n) -> n.endsWith(".txt"));
        List<ToolsPanel.Item> items = new ArrayList<>();
        if (names != null) {
            Arrays.sort(names, Collections.reverseOrder());
            for (String n : names) {
                File f = new File(folder(), n);
                String about;
                try {
                    about = host.getString(R.string.seconds, Macro.seconds(read(f)));
                } catch (IOException e) {
                    about = Ui.explain(host, e, false);
                }
                items.add(new ToolsPanel.Item(n.substring(0, n.length() - 4), about, () -> actions(f)));
            }
        }
        screen.set(items);
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private void record() {
        tools.job(R.string.record, false, 0, (c, busy) -> {
            Macro.record(c);
            return null;
        }, x -> state(Macro.RECORDING), null);
    }

    private void save() {
        tools.job(R.string.stop_save, false, 0, (c, busy) -> {
            String text = Macro.finish(c);
            String name = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(new Date()) + ".txt";
            File f = new File(folder(), name);
            if (!folder().isDirectory() && !folder().mkdirs()) throw new ToolException(ToolException.Code.LOCAL_IO, f.getPath());
            try {
                Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new ToolException(ToolException.Code.LOCAL_IO, String.valueOf(e.getMessage()), e);
            }
            return null;
        }, x -> {
            state(Macro.IDLE);
            render();
        }, null);
    }

    private void stop() {
        tools.job(R.string.stop, false, 0, (c, busy) -> {
            Macro.stop(c);
            return null;
        }, x -> state(Macro.IDLE), null);
    }

    private void actions(File f) {
        String name = f.getName().substring(0, f.getName().length() - 4);
        tools.menu(name, Arrays.asList(R.string.replay, R.string.show_text, R.string.rename, R.string.delete), w -> {
            if (w == R.string.replay) {
                tools.job(R.string.replay, false, 0, (c, busy) -> {
                    String text = read(f);
                    Macro.play(c, text);
                    return Macro.seconds(text);
                }, seconds -> {
                    state(Macro.PLAYING);
                    int at = shown;         // the PSP does not tell when it ends: the length is known
                    screen.root.postDelayed(() -> {
                        if (at == shown) state(Macro.IDLE);
                    }, (long) (seconds * 1000) + 1000);
                }, null);
            } else if (w == R.string.show_text) {
                try {
                    Ui.longText(host, R.string.recording, read(f), false);
                } catch (IOException e) {
                    Ui.error(host, e, false);
                }
            } else if (w == R.string.rename) {
                Ui.ask(host, R.string.rename, R.string.new_name, R.string.ok, typed -> {
                    String to = io.github.solomag.pspdb.proto.PspText.safeName(typed);
                    File target = new File(folder(), to + ".txt");
                    if (!to.isEmpty() && !target.exists() && f.renameTo(target)) render();
                });
            } else {
                Ui.confirm(host, host.getString(R.string.delete_q), name, R.string.delete, true, () -> {
                    f.delete();
                    render();
                });
            }
        });
    }
}
