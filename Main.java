import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;

/** Time Table Scheduler - plain Java web server (no frameworks). Run: java -cp out Main [port] */
public class Main {

    static final Path STATIC = findStatic();

    /** Finds the folder holding index.html (the project folder), even when started from bin/. */
    private static Path findStatic() {
        List<Path> tries = new ArrayList<>();
        tries.add(Paths.get("."));
        try {
            Path classes = Paths.get(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            tries.add(classes.resolve(".."));
        } catch (Exception ignored) { }
        for (Path p : tries) if (Files.isRegularFile(p.resolve("index.html"))) return p.toAbsolutePath().normalize();
        return Paths.get(".").toAbsolutePath().normalize();
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 5000;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", Main::handle);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Time Table Scheduler running at http://localhost:" + port);
    }

    // ---------------------------------------------------------------- routing
    private static void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (path.startsWith("/api/")) {
                switch (method + " " + path) {
                    case "POST /api/generate": json(ex, 200, generate(body(ex))); break;
                    case "POST /api/check": json(ex, 200, check(body(ex))); break;
                    case "POST /api/fix": json(ex, 200, fix(body(ex))); break;
                    case "POST /api/export": bytes(ex, export(body(ex)), XLSX, "Timetable.xlsx"); break;
                    case "POST /api/import": json(ex, 200, importXlsx(ex.getRequestBody().readAllBytes())); break;
                    case "GET /api/template": bytes(ex, template(), XLSX, "Timetable_Import_Template.xlsx"); break;
                    default: json(ex, 404, err("Unknown endpoint"));
                }
            } else if (method.equals("GET")) {
                serveStatic(ex, path);
            } else {
                json(ex, 405, err("Method not allowed"));
            }
        } catch (IllegalArgumentException | ClassCastException | NullPointerException | IndexOutOfBoundsException e) {
            json(ex, 400, err(e.getMessage() == null ? "Invalid request data" : e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            json(ex, 500, err("Server error: " + e.getMessage()));
        } finally {
            ex.close();
        }
    }

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    // ------------------------------------------------------------------ API
    @SuppressWarnings("unchecked")
    private static Map<String, Object> generate(Map<String, Object> req) {
        List<Scheduler.Subject> subs = parseSubjects((List<Object>) req.get("subjects"));
        if (subs.isEmpty()) throw new IllegalArgumentException("Add at least one subject");
        int sections = num(req.get("sections"), 3);
        if (sections < 1 || sections > 10) throw new IllegalArgumentException("Sections must be between 1 and 10");
        Scheduler.Layout lay = Scheduler.layout(
                Scheduler.parseTime(str(req.get("start"), "09:00")),
                Scheduler.parseTime(str(req.get("end"), "16:00")),
                num(req.get("periods"), 6));
        int[][][] grid = Scheduler.build(subs, sections, lay, new Random());
        Scheduler.fix(grid, subs, lay); // resolve faculty clashes straight away
        return result(subs, lay, grid);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> check(Map<String, Object> req) {
        List<Scheduler.Subject> subs = parseSubjects((List<Object>) req.get("subjects"));
        Scheduler.Layout lay = Scheduler.Layout.fromMap((Map<String, Object>) req.get("layout"));
        int[][][] grid = parseGrid(req.get("grid"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("conflicts", Scheduler.detect(grid, subs, lay));
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fix(Map<String, Object> req) {
        List<Scheduler.Subject> subs = parseSubjects((List<Object>) req.get("subjects"));
        Scheduler.Layout lay = Scheduler.Layout.fromMap((Map<String, Object>) req.get("layout"));
        int[][][] grid = parseGrid(req.get("grid"));
        Scheduler.fix(grid, subs, lay);
        return result(subs, lay, grid);
    }

    private static Map<String, Object> result(List<Scheduler.Subject> subs, Scheduler.Layout lay, int[][][] grid) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("layout", lay.toMap());
        m.put("grid", grid);
        m.put("conflicts", Scheduler.detect(grid, subs, lay));
        return m;
    }

    @SuppressWarnings("unchecked")
    private static byte[] export(Map<String, Object> req) throws IOException {
        List<Scheduler.Subject> subs = parseSubjects((List<Object>) req.get("subjects"));
        Scheduler.Layout lay = Scheduler.Layout.fromMap((Map<String, Object>) req.get("layout"));
        int[][][] grid = parseGrid(req.get("grid"));

        List<String> fills = new ArrayList<>();
        for (int i = 0; i < subs.size(); i++) fills.add(lighten(Scheduler.COLORS[i % Scheduler.COLORS.length].substring(1)));

        List<Xlsx.Sheet> sheets = new ArrayList<>();
        for (int sec = 0; sec < grid.length; sec++) {
            Xlsx.Sheet sh = new Xlsx.Sheet("Section " + (char) ('A' + sec));
            List<String> head = new ArrayList<>();
            head.add("Day");
            for (Scheduler.Slot s : lay.slots) head.add(s.lunch ? "LUNCH\n" + s.label : s.label);
            sh.row(head, Collections.nCopies(head.size(), Xlsx.ST_HEADER));
            for (int d = 0; d < Scheduler.DAYS.length; d++) {
                List<String> row = new ArrayList<>();
                List<Integer> st = new ArrayList<>();
                row.add(Scheduler.DAYS[d]);
                st.add(Xlsx.ST_HEADER);
                for (int s = 0; s < lay.size(); s++) {
                    int x = grid[sec][d][s];
                    if (lay.isLunch(s)) { row.add("LUNCH"); st.add(Xlsx.ST_LUNCH); }
                    else if (x < 0) { row.add(""); st.add(Xlsx.ST_DEFAULT); }
                    else {
                        Scheduler.Subject sb = subs.get(x);
                        row.add(sb.faculty.isEmpty() ? sb.name : sb.name + "\n" + sb.faculty);
                        st.add(Xlsx.ST_SUBJECT_BASE + x);
                    }
                }
                sh.row(row, st);
            }
            sh.widths = new double[lay.size() + 1];
            Arrays.fill(sh.widths, 18);
            sh.widths[0] = 14;
            sheets.add(sh);
        }

        // Faculty view: every period every teacher has
        Xlsx.Sheet fv = new Xlsx.Sheet("Faculty View");
        fv.row(List.of("Faculty", "Day", "Time", "Section", "Subject"), Collections.nCopies(5, Xlsx.ST_HEADER));
        TreeMap<String, List<List<String>>> byFaculty = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (int sec = 0; sec < grid.length; sec++)
            for (int d = 0; d < Scheduler.DAYS.length; d++)
                for (int s = 0; s < lay.size(); s++) {
                    int x = grid[sec][d][s];
                    if (x < 0 || lay.isLunch(s) || subs.get(x).faculty.isEmpty()) continue;
                    byFaculty.computeIfAbsent(subs.get(x).faculty, z -> new ArrayList<>()).add(
                            List.of(subs.get(x).faculty, Scheduler.DAYS[d], lay.slots.get(s).label,
                                    "Section " + (char) ('A' + sec), subs.get(x).name));
                }
        for (List<List<String>> rows : byFaculty.values())
            for (List<String> r : rows) fv.row(r, Collections.nCopies(5, Xlsx.ST_DEFAULT));
        fv.widths = new double[]{24, 14, 16, 14, 24};
        sheets.add(fv);
        return Xlsx.write(sheets, fills);
    }

    private static Map<String, Object> importXlsx(byte[] data) throws Exception {
        List<List<String>> rows = Xlsx.read(data);
        if (rows.isEmpty()) throw new IllegalArgumentException("The file is empty");
        int cSub = 0, cFac = 1, cPri = 2, cSec = 3, start = 0;
        List<String> head = rows.get(0);
        boolean hasHeader = false;
        for (int i = 0; i < head.size(); i++) {
            String h = head.get(i).toLowerCase();
            if (h.startsWith("subject")) { cSub = i; hasHeader = true; }
            else if (h.startsWith("faculty") || h.startsWith("teacher")) { cFac = i; hasHeader = true; }
            else if (h.startsWith("priority")) { cPri = i; hasHeader = true; }
            else if (h.startsWith("section")) { cSec = i; hasHeader = true; }
        }
        if (hasHeader) start = 1;
        List<Object> subjects = new ArrayList<>();
        int sections = 0;
        for (int r = start; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            String name = cell(row, cSub);
            if (name.isEmpty()) continue;
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("name", name);
            s.put("faculty", cell(row, cFac));
            s.put("priority", priorityName(parsePriority(cell(row, cPri))));
            subjects.add(s);
            String sc = cell(row, cSec);
            if (!sc.isEmpty()) {
                try { sections = Math.max(sections, (int) Math.round(Double.parseDouble(sc))); } catch (NumberFormatException ignored) { }
            }
        }
        if (subjects.isEmpty()) throw new IllegalArgumentException("No subjects found. Columns needed: Subject, Faculty, Priority, Sections");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subjects", subjects);
        m.put("sections", sections > 0 ? Math.min(sections, 10) : null);
        return m;
    }

    private static byte[] template() throws IOException {
        Xlsx.Sheet sh = new Xlsx.Sheet("Subjects");
        sh.row(List.of("Subject", "Faculty", "Priority", "Sections"), Collections.nCopies(4, Xlsx.ST_HEADER));
        String[][] demo = {{"Mathematics", "Mr. Rao", "High"}, {"Physics", "Ms. Devi", "High"},
                {"English", "Mrs. Sharma", "Medium"}, {"History", "Mr. Khan", "Medium"},
                {"Art", "Ms. Iyer", "Low"}, {"Music", "Mr. Paul", "Low"}};
        for (int i = 0; i < demo.length; i++)
            sh.row(List.of(demo[i][0], demo[i][1], demo[i][2], i == 0 ? "3" : ""), Collections.nCopies(4, Xlsx.ST_DEFAULT));
        sh.widths = new double[]{22, 22, 12, 12};
        return Xlsx.write(List.of(sh), List.of());
    }

    // -------------------------------------------------------------- helpers
    @SuppressWarnings("unchecked")
    private static List<Scheduler.Subject> parseSubjects(List<Object> list) {
        List<Scheduler.Subject> out = new ArrayList<>();
        if (list == null) return out;
        for (Object o : list) {
            Map<String, Object> m = (Map<String, Object>) o;
            String name = str(m.get("name"), "").trim();
            if (name.isEmpty()) continue;
            out.add(new Scheduler.Subject(name, str(m.get("faculty"), ""), parsePriority(str(m.get("priority"), "medium"))));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static int[][][] parseGrid(Object o) {
        List<Object> secs = (List<Object>) o;
        int[][][] g = new int[secs.size()][][];
        for (int a = 0; a < g.length; a++) {
            List<Object> days = (List<Object>) secs.get(a);
            g[a] = new int[days.size()][];
            for (int b = 0; b < days.size(); b++) {
                List<Object> slots = (List<Object>) days.get(b);
                g[a][b] = new int[slots.size()];
                for (int c = 0; c < slots.size(); c++) g[a][b][c] = ((Number) slots.get(c)).intValue();
            }
        }
        return g;
    }

    static int parsePriority(String p) {
        p = p.trim().toLowerCase();
        if (p.startsWith("h") || p.equals("1")) return 1;
        if (p.startsWith("l") || p.equals("3")) return 3;
        return 2;
    }

    static String priorityName(int p) { return p == 1 ? "High" : p == 3 ? "Low" : "Medium"; }

    private static String cell(List<String> row, int i) { return i < row.size() ? row.get(i).trim() : ""; }

    private static String lighten(String hex) {
        int r = Integer.parseInt(hex.substring(0, 2), 16), g = Integer.parseInt(hex.substring(2, 4), 16),
                b = Integer.parseInt(hex.substring(4, 6), 16);
        r = r + (255 - r) * 75 / 100; g = g + (255 - g) * 75 / 100; b = b + (255 - b) * 75 / 100;
        return String.format("%02X%02X%02X", r, g, b);
    }

    private static String str(Object o, String def) { return o == null ? def : o.toString(); }

    private static int num(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Number) return ((Number) o).intValue();
        return Integer.parseInt(o.toString().trim());
    }

    private static Map<String, Object> err(String msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", msg);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        String text = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Object o = Json.parse(text);
        if (!(o instanceof Map)) throw new IllegalArgumentException("Expected a JSON object");
        return (Map<String, Object>) o;
    }

    private static void json(HttpExchange ex, int code, Object o) throws IOException {
        byte[] b = Json.stringify(o).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        ex.getResponseBody().write(b);
    }

    private static void bytes(HttpExchange ex, byte[] b, String type, String filename) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
    }

    private static void serveStatic(HttpExchange ex, String path) throws IOException {
        if (path.equals("/")) path = "/index.html";
        Path f = STATIC.resolve(path.substring(1)).normalize();
        String low = f.getFileName().toString().toLowerCase();
        boolean web = low.endsWith(".html") || low.endsWith(".css") || low.endsWith(".js");
        if (!web || !f.startsWith(STATIC) || !Files.isRegularFile(f)) {
            json(ex, 404, err("Not found"));
            return;
        }
        String n = f.getFileName().toString();
        String type = n.endsWith(".html") ? "text/html; charset=utf-8"
                : n.endsWith(".css") ? "text/css; charset=utf-8"
                : n.endsWith(".js") ? "application/javascript; charset=utf-8" : "application/octet-stream";
        byte[] b = Files.readAllBytes(f);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
    }
}
