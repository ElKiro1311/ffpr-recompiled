package android.net;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Uri {
    private final List<String> segments;

    private Uri(List<String> segments) {
        this.segments = segments;
    }

    public static Uri parse(String s) {
        // Minimal parser for content://authority/seg1/seg2/...
        int scheme = s.indexOf("://");
        String rest = scheme >= 0 ? s.substring(scheme + 3) : s;
        int slash = rest.indexOf('/');
        String path = slash >= 0 ? rest.substring(slash + 1) : "";
        List<String> out = new ArrayList<>();
        if (!path.isEmpty()) {
            for (String p : path.split("/")) {
                if (!p.isEmpty()) out.add(p);
            }
        }
        return new Uri(Collections.unmodifiableList(out));
    }

    public List<String> getPathSegments() {
        return segments;
    }
}
