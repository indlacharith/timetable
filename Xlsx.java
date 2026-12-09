import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** Tiny .xlsx reader / writer built on java.util.zip, so no extra libraries are needed. */
final class Xlsx {
    private Xlsx() {}

    // ================================================================ WRITER
    static final class Sheet {
        final String name;
        final List<List<String>> rows = new ArrayList<>();
        final List<List<Integer>> styles = new ArrayList<>();
        double[] widths;

        Sheet(String name) { this.name = name; }

        void row(List<String> values, List<Integer> style) { rows.add(values); styles.add(style); }
    }

    static final int ST_DEFAULT = 0, ST_HEADER = 1, ST_LUNCH = 2, ST_SUBJECT_BASE = 3;

    /** fillColors: hex colours (without #) for subject styles ST_SUBJECT_BASE + i */
    static byte[] write(List<Sheet> sheets, List<String> fillColors) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            StringBuilder ct = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                    + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
            for (int i = 1; i <= sheets.size(); i++)
                ct.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                        .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
            ct.append("</Types>");
            put(z, "[Content_Types].xml", ct.toString());

            put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                    + "</Relationships>");

            StringBuilder wb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
                    + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>");
            StringBuilder rels = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            for (int i = 1; i <= sheets.size(); i++) {
                wb.append("<sheet name=\"").append(esc(sheets.get(i - 1).name)).append("\" sheetId=\"").append(i)
                        .append("\" r:id=\"rId").append(i).append("\"/>");
                rels.append("<Relationship Id=\"rId").append(i)
                        .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                        .append(i).append(".xml\"/>");
            }
            wb.append("</sheets></workbook>");
            rels.append("<Relationship Id=\"rId").append(sheets.size() + 1)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>");
            put(z, "xl/workbook.xml", wb.toString());
            put(z, "xl/_rels/workbook.xml.rels", rels.toString());
            put(z, "xl/styles.xml", styles(fillColors));

            for (int i = 0; i < sheets.size(); i++) put(z, "xl/worksheets/sheet" + (i + 1) + ".xml", sheetXml(sheets.get(i)));
        }
        return bos.toByteArray();
    }

    private static String styles(List<String> colors) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font>"
                + "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>");
        int nFills = 4 + colors.size();
        b.append("<fills count=\"").append(nFills).append("\">")
                .append("<fill><patternFill patternType=\"none\"/></fill>")
                .append("<fill><patternFill patternType=\"gray125\"/></fill>")
                .append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFD9D9D9\"/></patternFill></fill>")
                .append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFEEEEEE\"/></patternFill></fill>");
        for (String c : colors)
            b.append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF").append(c).append("\"/></patternFill></fill>");
        b.append("</fills><borders count=\"2\"><border><left/><right/><top/><bottom/><diagonal/></border>"
                + "<border><left style=\"thin\"/><right style=\"thin\"/><top style=\"thin\"/><bottom style=\"thin\"/><diagonal/></border></borders>"
                + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>");
        b.append("<cellXfs count=\"").append(3 + colors.size()).append("\">")
                .append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>")
                .append("<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"center\" vertical=\"center\" wrapText=\"1\"/></xf>")
                .append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"3\" borderId=\"1\" xfId=\"0\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"center\" vertical=\"center\"/></xf>");
        for (int i = 0; i < colors.size(); i++)
            b.append("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"").append(4 + i)
                    .append("\" borderId=\"1\" xfId=\"0\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"center\" vertical=\"center\" wrapText=\"1\"/></xf>");
        b.append("</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>");
        return b.toString();
    }

    private static String sheetXml(Sheet sh) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        if (sh.widths != null) {
            b.append("<cols>");
            for (int i = 0; i < sh.widths.length; i++)
                b.append("<col min=\"").append(i + 1).append("\" max=\"").append(i + 1)
                        .append("\" width=\"").append(sh.widths[i]).append("\" customWidth=\"1\"/>");
            b.append("</cols>");
        }
        b.append("<sheetData>");
        for (int r = 0; r < sh.rows.size(); r++) {
            List<String> row = sh.rows.get(r);
            List<Integer> st = sh.styles.get(r);
            b.append("<row r=\"").append(r + 1).append("\"");
            if (row.stream().anyMatch(v -> v != null && v.contains("\n"))) b.append(" ht=\"36\" customHeight=\"1\"");
            b.append(">");
            for (int c = 0; c < row.size(); c++) {
                String v = row.get(c);
                int style = c < st.size() ? st.get(c) : 0;
                b.append("<c r=\"").append(colName(c)).append(r + 1).append("\" s=\"").append(style).append("\"");
                if (v == null || v.isEmpty()) b.append("/>");
                else b.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(esc(v)).append("</t></is></c>");
            }
            b.append("</row>");
        }
        b.append("</sheetData></worksheet>");
        return b.toString();
    }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }

    static String colName(int c) {
        StringBuilder s = new StringBuilder();
        for (c++; c > 0; c = (c - 1) / 26) s.insert(0, (char) ('A' + (c - 1) % 26));
        return s.toString();
    }

    private static String esc(String t) {
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // ================================================================ READER
    /** Reads the first worksheet of an .xlsx file into rows of strings. */
    static List<List<String>> read(byte[] data) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                files.put(e.getName(), zin.readAllBytes());
            }
        }
        if (!files.containsKey("xl/workbook.xml")) throw new IllegalArgumentException("This is not a valid .xlsx file");

        List<String> shared = new ArrayList<>();
        if (files.containsKey("xl/sharedStrings.xml")) {
            Document d = dom(files.get("xl/sharedStrings.xml"));
            NodeList sis = d.getElementsByTagName("si");
            for (int i = 0; i < sis.getLength(); i++) shared.add(textOf((Element) sis.item(i)));
        }

        String sheetPath = firstSheetPath(files);
        if (sheetPath == null || !files.containsKey(sheetPath)) throw new IllegalArgumentException("No worksheet found in file");
        Document sd = dom(files.get(sheetPath));
        NodeList cells = sd.getElementsByTagName("c");
        TreeMap<Integer, TreeMap<Integer, String>> grid = new TreeMap<>();
        for (int i = 0; i < cells.getLength(); i++) {
            Element c = (Element) cells.item(i);
            String ref = c.getAttribute("r");
            int col = 0, k = 0;
            while (k < ref.length() && Character.isLetter(ref.charAt(k))) col = col * 26 + (Character.toUpperCase(ref.charAt(k++)) - 'A' + 1);
            int row = Integer.parseInt(ref.substring(k));
            String t = c.getAttribute("t"), val;
            if (t.equals("inlineStr")) val = textOf(c);
            else {
                NodeList vs = c.getElementsByTagName("v");
                if (vs.getLength() == 0) continue;
                String v = vs.item(0).getTextContent();
                val = t.equals("s") ? shared.get(Integer.parseInt(v.trim())) : v;
            }
            grid.computeIfAbsent(row, z -> new TreeMap<>()).put(col - 1, val == null ? "" : val.trim());
        }
        List<List<String>> out = new ArrayList<>();
        for (TreeMap<Integer, String> r : grid.values()) {
            int max = r.lastKey();
            List<String> row = new ArrayList<>();
            for (int i = 0; i <= max; i++) row.add(r.getOrDefault(i, ""));
            out.add(row);
        }
        return out;
    }

    private static String firstSheetPath(Map<String, byte[]> files) throws Exception {
        Document wb = dom(files.get("xl/workbook.xml"));
        NodeList sheets = wb.getElementsByTagName("sheet");
        if (sheets.getLength() == 0) return null;
        String rid = ((Element) sheets.item(0)).getAttribute("r:id");
        if (files.containsKey("xl/_rels/workbook.xml.rels") && !rid.isEmpty()) {
            Document rels = dom(files.get("xl/_rels/workbook.xml.rels"));
            NodeList rl = rels.getElementsByTagName("Relationship");
            for (int i = 0; i < rl.getLength(); i++) {
                Element r = (Element) rl.item(i);
                if (r.getAttribute("Id").equals(rid)) {
                    String target = r.getAttribute("Target");
                    return target.startsWith("/") ? target.substring(1) : "xl/" + target;
                }
            }
        }
        return "xl/worksheets/sheet1.xml";
    }

    private static String textOf(Element e) {
        StringBuilder b = new StringBuilder();
        NodeList ts = e.getElementsByTagName("t");
        for (int i = 0; i < ts.getLength(); i++) b.append(ts.item(i).getTextContent());
        return b.toString();
    }

    private static Document dom(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setNamespaceAware(false);
        DocumentBuilder b = f.newDocumentBuilder();
        return b.parse(new ByteArrayInputStream(xml));
    }
}
