package io.github.solomag.pspdb.proto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Just enough JSON for the manifest of a save copy, the same format the PC tool writes. */
final class Json {
    private final String s;
    private int i;
    private int depth;

    private Json(String s) {
        this.s = s;
    }

    /** Maps, lists, strings, Longs, booleans as strings; IllegalArgumentException when it is not JSON. */
    static Object parse(String text) {
        Json j = new Json(text);
        try {
            Object v = j.value();
            j.space();
            if (j.i != text.length()) throw new IllegalArgumentException("trailing text");
            return v;
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("cut short", e);
        }
    }

    private void space() {
        while (i < s.length() && s.charAt(i) <= ' ') i++;
    }

    private char next() {
        space();
        return s.charAt(i++);
    }

    private Object value() {
        if (++depth > 8) throw new IllegalArgumentException("too deep");
        char c = next();
        Object out;
        if (c == '{') {
            Map<String, Object> m = new LinkedHashMap<>();
            for (char n = next(); n != '}'; n = next()) {
                if (n == ',') n = next();
                if (n != '"') throw new IllegalArgumentException("key");
                String k = string();
                if (next() != ':') throw new IllegalArgumentException("colon");
                m.put(k, value());
            }
            out = m;
        } else if (c == '[') {
            List<Object> l = new ArrayList<>();
            while (true) {
                space();
                if (s.charAt(i) == ']') break;
                if (s.charAt(i) == ',') i++;
                l.add(value());
            }
            i++;
            out = l;
        } else if (c == '"') {
            out = string();
        } else {
            int from = i - 1;
            while (i < s.length() && ",]} \r\n\t".indexOf(s.charAt(i)) < 0) i++;
            String word = s.substring(from, i);
            out = word.matches("-?\\d+") ? (Object) Long.parseLong(word) : word;
        }
        depth--;
        return out;
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        for (char c = s.charAt(i++); c != '"'; c = s.charAt(i++)) {
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = s.charAt(i++);
            switch (e) {
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: b.append(e);
            }
        }
        return b.toString();
    }

    static String quote(String text) {
        StringBuilder b = new StringBuilder("\"");
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < ' ') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
