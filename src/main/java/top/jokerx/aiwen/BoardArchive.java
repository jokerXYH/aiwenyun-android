package top.jokerx.aiwen;

import java.io.*;
import java.util.*;
import java.util.zip.*;

final class BoardArchive {
    interface Source { InputStream open() throws IOException; }
    private final Map<String,Source> entries = new LinkedHashMap<>();
    private final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    void add(String title, Source source) {
        String base = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").trim();
        if (base.isEmpty()) base = "课堂板书";
        if (base.length()>62) base=base.substring(0,62);
        String name=base+".pdf";
        for (int i=2; !names.add(name); i++) name=base+" ("+i+").pdf";
        entries.put(name,source);
    }

    int size() { return entries.size(); }

    void write(OutputStream file) throws IOException {
        byte[] buffer = new byte[65536];
        try (ZipOutputStream zip = new ZipOutputStream(file)) {
            zip.setLevel(Deflater.BEST_SPEED);
            for (Map.Entry<String,Source> entry : entries.entrySet()) {
                try (InputStream in = entry.getValue().open()) {
                    if (in==null) throw new IOException("无法读取 PDF");
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    long count=0;
                    for (int n; (n=in.read(buffer))!=-1;) {
                        zip.write(buffer,0,n);
                        count+=n;
                    }
                    if (count==0) throw new IOException("PDF 为空");
                    zip.closeEntry();
                }
            }
        }
    }
}
