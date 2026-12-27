import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Which nodes a label means, and which app is on top. No Android class here: the Go tests run it on the PC. */
class Match {
    /** What pp prints about a label that is not the given one ("" for the same). */
    String note = "";
    final List<Integer> hits = new ArrayList<>();

    /** Each name is {text, description}. Exact first, then any case, then the one label with a state after it, then with part the one label that contains it. */
    Match(List<String[]> names, String label, boolean part) {
        if (label.isEmpty()) return;
        take(names, label);
        if (!hits.isEmpty()) return;
        String low = fold(label);
        Set<String> found = new LinkedHashSet<>();
        for (String[] n : names) for (String t : n) if (fold(t).equals(low)) found.add(t);
        // "Search, Tab 2 of 4" is Search: a description has the state of a control after a comma. In a text, a comma is only a comma.
        if (found.isEmpty()) for (String[] n : names) if (fold(n[1]).startsWith(low + ", ")) found.add(n[1]);
        if (found.isEmpty() && part && label.codePointCount(0, label.length()) > 2)
            for (String[] n : names) for (String t : n) if (fold(t).contains(low)) found.add(t);
        if (found.size() != 1) return;
        String name = found.iterator().next();
        take(names, name);
        if (part) note = "pp: took \"" + cut(name, 100) + "\" for \"" + label + "\"";
    }

    private void take(List<String[]> names, String label) {
        for (int i = 0; i < names.size(); i++) if (names.get(i)[0].equals(label) || names.get(i)[1].equals(label)) hits.add(i);
    }

    private static final Pattern RECORD = Pattern.compile("ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/");

    /** The package of the top activity of a display in `dumpsys activity activities`, "" for none. The first record is the top one.
     *  The app on another display never counts. */
    static String top(String dump, int display) {
        boolean on = false;
        for (String l : dump.split("\n")) {
            if (l.startsWith("Display #")) on = l.startsWith("Display #" + display + " ");
            else if (on && (l.contains("topResumedActivity") || display == 0 && l.contains("mResumedActivity"))) { // mResumedActivity: Android 9
                Matcher m = RECORD.matcher(l);
                if (m.find()) return m.group(1);
            }
        }
        return "";
    }

    static String fold(String s) { return s.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT); }

    static String cut(String s, int n) { return s.codePointCount(0, s.length()) <= n ? s : s.substring(0, s.offsetByCodePoints(0, n)); }
}
