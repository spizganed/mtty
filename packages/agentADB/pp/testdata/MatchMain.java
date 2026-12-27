import java.nio.file.*;
import java.util.*;

/** Runs server/Match.java for the Go tests. top FILE DISPLAY..., or hits PART LABEL with "text NUL description NUL" on stdin. */
public class MatchMain {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("top")) {
            String dump = new String(Files.readAllBytes(Paths.get(a[1])), "UTF-8");
            for (int i = 2; i < a.length; i++) System.out.println(Match.top(dump, Integer.parseInt(a[i])));
            return;
        }
        String[] f = new String(System.in.readAllBytes(), "UTF-8").split("\0", -1);
        List<String[]> names = new ArrayList<>();
        for (int i = 0; i + 1 < f.length; i += 2) names.add(new String[] {f[i], f[i + 1]});
        for (int i = 1; i + 1 < a.length; i += 2) {
            Match m = new Match(names, a[i + 1], a[i].equals("part"));
            System.out.println(m.hits + "|" + !m.note.isEmpty());
        }
    }
}
