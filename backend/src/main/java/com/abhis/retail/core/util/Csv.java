package com.abhis.retail.core.util;

import java.util.ArrayList;
import java.util.List;

/** Minimal RFC 4180 reader: quoted fields, doubled quotes, commas and line breaks inside quotes, CRLF or LF, optional byte-order mark. */
public final class Csv {
    private Csv() {}

    public static List<List<String>> parse(String text) {
        if (text == null) return List.of();
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        List<List<String>> rows = new ArrayList<>(); List<String> row = new ArrayList<>(); StringBuilder f = new StringBuilder();
        boolean quoted = false, fieldStarted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') { if (i + 1 < text.length() && text.charAt(i + 1) == '"') { f.append('"'); i++; } else quoted = false; }
                else f.append(c);
            } else if (c == '"' && f.length() == 0 && !fieldStarted) { quoted = true; fieldStarted = true; }
            else if (c == ',') { row.add(f.toString()); f.setLength(0); fieldStarted = false; }
            else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(f.toString()); f.setLength(0); fieldStarted = false;
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row);   // skip blank lines
                row = new ArrayList<>();
            } else { f.append(c); fieldStarted = true; }
        }
        if (quoted) throw new IllegalArgumentException("A quoted value is never closed.");
        if (fieldStarted || f.length() > 0 || !row.isEmpty()) { row.add(f.toString()); if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row); }
        return rows;
    }
}
