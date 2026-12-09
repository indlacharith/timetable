import java.util.*;

/**
 * Timetable engine.
 *  - priority based period allocation (Low = 2 / week, Medium = 4 / week, High = the rest)
 *  - constraint based placement: spread over days, no faculty double-booking across sections
 *  - conflict detection and automatic fixing by swapping periods inside a section
 *
 * A timetable for one section is an int[day][slot] where the value is a subject index,
 * or -1 for an empty / lunch cell.
 */
final class Scheduler {

    static final String[] DAYS = {"Monday", "Tuesday", "Wednesday", "Thursday", "Friday"};
    static final String[] COLORS = {
            "#2563eb", "#16a34a", "#d97706", "#9333ea", "#dc2626", "#0891b2",
            "#db2777", "#65a30d", "#ea580c", "#4f46e5", "#0d9488", "#a16207"};
    static final int LUNCH_MINUTES = 45;

    private Scheduler() {}

    // ------------------------------------------------------------ data types
    static final class Subject {
        final String name, faculty;
        final int priority; // 1 = High, 2 = Medium, 3 = Low

        Subject(String name, String faculty, int priority) {
            this.name = name;
            this.faculty = faculty == null ? "" : faculty.trim();
            this.priority = priority;
        }
    }

    static final class Slot {
        final String label;
        final boolean lunch;

        Slot(String label, boolean lunch) { this.label = label; this.lunch = lunch; }
    }

    static final class Layout {
        final List<Slot> slots = new ArrayList<>();
        int periods;

        int size() { return slots.size(); }
        boolean isLunch(int i) { return slots.get(i).lunch; }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("days", DAYS);
            m.put("periods", periods);
            List<Object> sl = new ArrayList<>();
            for (Slot s : slots) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("label", s.label);
                x.put("lunch", s.lunch);
                sl.add(x);
            }
            m.put("slots", sl);
            return m;
        }

        @SuppressWarnings("unchecked")
        static Layout fromMap(Map<String, Object> m) {
            Layout l = new Layout();
            l.periods = ((Number) m.get("periods")).intValue();
            for (Object o : (List<Object>) m.get("slots")) {
                Map<String, Object> x = (Map<String, Object>) o;
                l.slots.add(new Slot((String) x.get("label"), Boolean.TRUE.equals(x.get("lunch"))));
            }
            return l;
        }
    }

    // ---------------------------------------------------------------- layout
    static int parseTime(String hhmm) {
        String[] p = hhmm.trim().split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
    }

    static String fmt(int min) { return String.format("%02d:%02d", min / 60, min % 60); }

    /** Builds the day layout. A 45 minute lunch break is put in the middle of the day. */
    static Layout layout(int startMin, int endMin, int periods) {
        if (periods < 2 || periods > 12) throw new IllegalArgumentException("Periods per day must be between 2 and 12");
        int teaching = endMin - startMin - LUNCH_MINUTES;
        int len = teaching / periods / 5 * 5;          // round periods down to a multiple of 5 minutes
        int lunch = endMin - startMin - len * periods;  // lunch absorbs the leftover time (>= 45 min)
        if (len < 20)
            throw new IllegalArgumentException("Not enough time: each period would be shorter than 20 minutes");
        Layout l = new Layout();
        l.periods = periods;
        int t = startMin;
        for (int i = 0; i < periods; i++) {
            if (i == periods / 2) {
                l.slots.add(new Slot(fmt(t) + "-" + fmt(t + lunch), true));
                t += lunch;
            }
            l.slots.add(new Slot(fmt(t) + "-" + fmt(t + len), false));
            t += len;
        }
        return l;
    }

    // ------------------------------------------------------------ allocation
    /** How many periods per week each subject gets (sums to {@code total} whenever possible). */
    static int[] allocate(List<Subject> subs, int total) {
        int n = subs.size();
        int[] c = new int[n];
        int high = 0, sum = 0;
        for (int i = 0; i < n; i++) {
            int pr = subs.get(i).priority;
            if (pr == 1) high++;
            else { c[i] = pr == 3 ? 2 : 4; sum += c[i]; }
        }
        // make room so that every high priority subject gets at least one period
        while (sum + high > total) {
            int best = -1;
            for (int i = 0; i < n; i++)
                if (subs.get(i).priority != 1 && c[i] > 1 && (best < 0 || c[i] > c[best])) best = i;
            if (best < 0) break;
            c[best]--; sum--;
        }
        int remaining = total - sum;
        if (remaining <= 0) return c;
        List<Integer> pool = new ArrayList<>();
        for (int i = 0; i < n; i++) if (subs.get(i).priority == 1) pool.add(i);
        if (pool.isEmpty()) for (int i = 0; i < n; i++) if (subs.get(i).priority == 2) pool.add(i);
        if (pool.isEmpty()) for (int i = 0; i < n; i++) pool.add(i);
        for (int k = 0; k < remaining && !pool.isEmpty(); k++) c[pool.get(k % pool.size())]++;
        return c;
    }

    // ------------------------------------------------------------- building
    static int[][][] build(List<Subject> subs, int sections, Layout lay, Random rnd) {
        int nd = DAYS.length, ns = lay.size();
        int[][][] grid = new int[sections][nd][ns];
        for (int[][] a : grid) for (int[] b : a) Arrays.fill(b, -1);

        int[] counts = allocate(subs, nd * lay.periods);
        Integer[] order = new Integer[subs.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> counts[b] - counts[a]);

        int[][][] dayCount = new int[sections][subs.size()][nd];
        int max = 0;
        for (int c : counts) max = Math.max(max, c);

        // teaching position of every slot (0 = first period of the day)
        int[] pos = new int[ns];
        int k = 0;
        for (int i = 0; i < ns; i++) pos[i] = lay.isLunch(i) ? -1 : k++;

        for (int round = 0; round < max; round++) {
            for (int si : order) {
                if (counts[si] <= round) continue;
                for (int sec = 0; sec < sections; sec++) place(grid, subs, lay, pos, dayCount, sec, si, rnd);
            }
        }
        return grid;
    }

    private static void place(int[][][] grid, List<Subject> subs, Layout lay, int[] pos,
                              int[][][] dayCount, int sec, int si, Random rnd) {
        Subject sub = subs.get(si);
        double bestFree = Double.MAX_VALUE, bestAny = Double.MAX_VALUE;
        int fd = -1, fs = -1, ad = -1, as = -1;
        for (int d = 0; d < DAYS.length; d++) {
            for (int s = 0; s < lay.size(); s++) {
                if (lay.isLunch(s) || grid[sec][d][s] != -1) continue;
                double score = dayCount[sec][si][d] * 100.0 + rnd.nextDouble() * 5;
                if (sub.priority == 1) score += pos[s] * 3;                       // mornings
                else if (sub.priority == 3) score += (lay.periods - 1 - pos[s]) * 3; // afternoons
                if (score < bestAny) { bestAny = score; ad = d; as = s; }
                if (!busyElsewhere(grid, subs, sec, d, s, sub.faculty) && score < bestFree) {
                    bestFree = score; fd = d; fs = s;
                }
            }
        }
        int d = fd >= 0 ? fd : ad, s = fd >= 0 ? fs : as;
        if (d < 0) return;
        grid[sec][d][s] = si;
        dayCount[sec][si][d]++;
    }

    /** True when the faculty is already teaching another section at this day/slot. */
    static boolean busyElsewhere(int[][][] grid, List<Subject> subs, int exceptSec, int d, int s, String faculty) {
        if (faculty == null || faculty.isEmpty()) return false;
        for (int sec = 0; sec < grid.length; sec++) {
            if (sec == exceptSec) continue;
            int x = grid[sec][d][s];
            if (x >= 0 && subs.get(x).faculty.equalsIgnoreCase(faculty)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------ conflicts
    static List<Map<String, Object>> detect(int[][][] grid, List<Subject> subs, Layout lay) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int d = 0; d < DAYS.length; d++) {
            for (int s = 0; s < lay.size(); s++) {
                if (lay.isLunch(s)) continue;
                Map<String, List<Integer>> byFaculty = new LinkedHashMap<>();
                for (int sec = 0; sec < grid.length; sec++) {
                    int x = grid[sec][d][s];
                    if (x < 0 || subs.get(x).faculty.isEmpty()) continue;
                    byFaculty.computeIfAbsent(subs.get(x).faculty.toLowerCase(), z -> new ArrayList<>()).add(sec);
                }
                for (Map.Entry<String, List<Integer>> e : byFaculty.entrySet()) {
                    if (e.getValue().size() < 2) continue;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("day", d);
                    m.put("slot", s);
                    m.put("faculty", subs.get(grid[e.getValue().get(0)][d][s]).faculty);
                    m.put("sections", e.getValue());
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** Tries to resolve conflicts by swapping periods inside the clashing section. */
    @SuppressWarnings("unchecked")
    static void fix(int[][][] grid, List<Subject> subs, Layout lay) {
        for (int iter = 0; iter < 300; iter++) {
            List<Map<String, Object>> conflicts = detect(grid, subs, lay);
            if (conflicts.isEmpty()) return;
            boolean progress = false;
            for (Map<String, Object> c : conflicts) {
                int d = (Integer) c.get("day"), s = (Integer) c.get("slot");
                List<Integer> secs = (List<Integer>) c.get("sections");
                for (int i = 1; i < secs.size() && !progress; i++) {
                    if (trySwap(grid, subs, lay, secs.get(i), d, s)) progress = true;
                }
                if (progress) break;
            }
            if (!progress) return;
        }
    }

    private static boolean trySwap(int[][][] grid, List<Subject> subs, Layout lay, int sec, int d, int s) {
        int a = grid[sec][d][s];
        String fa = subs.get(a).faculty;
        for (int d2 = 0; d2 < DAYS.length; d2++) {
            for (int s2 = 0; s2 < lay.size(); s2++) {
                if (lay.isLunch(s2) || (d2 == d && s2 == s)) continue;
                int b = grid[sec][d2][s2];
                String fb = b >= 0 ? subs.get(b).faculty : "";
                if (!busyElsewhere(grid, subs, sec, d2, s2, fa) && !busyElsewhere(grid, subs, sec, d, s, fb)) {
                    grid[sec][d][s] = b;
                    grid[sec][d2][s2] = a;
                    return true;
                }
            }
        }
        return false;
    }
}
