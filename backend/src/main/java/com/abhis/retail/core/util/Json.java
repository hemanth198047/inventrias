package com.abhis.retail.core.util;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;

/** Tiny dependency-free JSON writer for audit-log detail payloads. Output only. */
public final class Json {
    private Json() {}
    public static String write(Object value) { StringBuilder sb = new StringBuilder(); append(sb, value); return sb.toString(); }
    private static void append(StringBuilder sb, Object v) {
        if (v == null) sb.append("null");
        else if (v instanceof Boolean || v instanceof Integer || v instanceof Long || v instanceof java.math.BigDecimal || v instanceof java.math.BigInteger) sb.append(v);
        else if (v instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) throw new IllegalArgumentException("non-finite number");
            sb.append(n);
        } else if (v instanceof Map<?, ?> m) {
            sb.append('{'); Iterator<? extends Map.Entry<?, ?>> it = m.entrySet().iterator();
            while (it.hasNext()) { Map.Entry<?, ?> e = it.next(); string(sb, String.valueOf(e.getKey())); sb.append(':'); append(sb, e.getValue()); if (it.hasNext()) sb.append(','); }
            sb.append('}');
        } else if (v instanceof Collection<?> c) {
            sb.append('['); Iterator<?> it = c.iterator();
            while (it.hasNext()) { append(sb, it.next()); if (it.hasNext()) sb.append(','); }
            sb.append(']');
        } else string(sb, v.toString());
    }
    private static void string(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        sb.append('"');
    }
}
