package nu.fgv.migration.propose;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds records as ordered maps, leaving out null values, so the proposals stay short and only say what is known.
 */
public final class Records {

    private Records() {
    }

    public static Map<String, Object> of(final Object... keyValues) {
        final Map<String, Object> map = new LinkedHashMap<>();

        for (int i = 0; i < keyValues.length; i += 2) {
            put(map, (String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    public static Map<String, Object> put(final Map<String, Object> map, final String key, final Object value) {
        if (value != null && !(value instanceof String text && text.isBlank())
            && !(value instanceof java.util.Collection<?> list && list.isEmpty())) {
            map.put(key, value);
        }
        return map;
    }

    /** A match note: how (exact, fuzzy, none), the score and why. */
    public static Map<String, Object> match(final String how, final double score, final String why) {
        return of("how", how, "score", Math.round(score * 100) / 100.0, "why", why);
    }
}
