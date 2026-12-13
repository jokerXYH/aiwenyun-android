package top.jokerx.aiwen;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.provider.MediaStore;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

final class BoardPdf {
    private static class Page {
        final int kind, group, index;
        final long time;
        String path;
        Page(int kind, int group, int index, long time, String path) {
            this.kind = kind;
            this.group = group;
            this.index = index;
            this.time = time;
            this.path = path;
        }
    }

    private final List<Page> pages = new ArrayList<>();
    private final ArrayList<Long> offsets = new ArrayList<>();
    private OutputStream out;
    private long position;

    private void add(int kind, int group, int index, long time, String path) {
        if (path.matches("(?i).+\\.(png|jpe?g|gif|bmp)(\\?.*)?"))
            pages.add(new Page(kind, group, index, time, path));
    }

    private static JSONArray array(JSONObject obj, String key) {
        JSONArray items = obj.optJSONArray(key);
        return items == null ? new JSONArray() : items;
    }

    BoardPdf(JSONObject data, boolean byType, boolean[] types) throws Exception {
        JSONArray commands = array(data, "cmds");
        for (int i = 0; i < commands.length(); i++) {
            JSONArray c = commands.optJSONArray(i);
            if (c != null && c.optInt(1) == 215) add(0,0,i,c.optLong(7),c.optString(6));
        }
        JSONArray course = array(data, "coursewares");
        for (int i = 0; i < course.length(); i++) {
            JSONArray notes = array(course.getJSONObject(i), "bs");
            for (int j = 0; j < notes.length(); j++) {
                JSONObject note = notes.getJSONObject(j);
                add(2,i,note.optInt("pageno",j),note.optLong("BsTime"),note.optString("path"));
            }
        }
        JSONArray small = array(data, "smallboards");
        for (int i = 0; i < small.length(); i++) {
            JSONObject obj = small.optJSONObject(i);
            if (obj == null) continue;
            JSONArray entries = array(obj,"bs");
            if (entries.length() > 0 && entries.optJSONObject(0) != null) {
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject entry = entries.optJSONObject(j);
                    if (entry != null) add(1,i,j,entry.optLong("BsTime"),entry.optString("path"));
                }
                continue;
            }
            long time = obj.optLong("BsTime", obj.optLong("time"));
            for (Iterator<String> keys = obj.keys(); keys.hasNext();) {
                Object v = obj.get(keys.next());
                if (v instanceof String) add(1,i,0,time,(String)v);
                if (v instanceof JSONArray) {
                    JSONArray images = (JSONArray)v;
                    for (int j = 0; j < images.length(); j++) add(1,i,j,time,images.optString(j));
                }
            }
        }
        if (pages.isEmpty()) throw new Classroom.Problem("没有可导出的板书");
        pages.removeIf(p -> !types[p.kind]);
        if (pages.isEmpty()) throw new Classroom.Problem("没有所选类型的板书");
        if (byType) pages.sort(Comparator.comparingInt((Page p) -> p.kind).thenComparingInt(p -> p.group)
            .thenComparingInt(p -> p.index).thenComparingLong(p -> p.time));
        else pages.sort(Comparator.comparingLong(p -> p.time));
        String prefix = data.optString("pathprefix").replaceAll("/+$", "");
        for (Page page : pages) {
            if (!page.path.startsWith("https://") && !prefix.isEmpty())
                page.path = prefix + "/" + page.path.replaceFirst("^/+", "");
        }
    }

    private void write(String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        out.write(bytes);
        position += bytes.length;
    }

    private void object(String body) throws IOException {
        offsets.add(position);
        write(offsets.size() + " 0 obj\n" + body);
    }

    private void image(byte[] data, int number) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        int w = o.outWidth, h = o.outHeight;
        if (w < 1 || h < 1) throw new Classroom.Problem("第 " + number + " 页图片无效");
        if (!"image/jpeg".equals(o.outMimeType)) {
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while ((long)w * h / o.inSampleSize / o.inSampleSize > 10000000) o.inSampleSize *= 2;
            o.inMutable = true;
            Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (bitmap == null) throw new Classroom.Problem("第 " + number + " 页无法解码");
            try {
                w = bitmap.getWidth();
                h = bitmap.getHeight();
                if (bitmap.hasAlpha()) new Canvas(bitmap).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER);
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 96, encoded))
                    throw new Classroom.Problem("图片转换失败");
                data = encoded.toByteArray();
            } finally { bitmap.recycle(); }
        }
        double scale = Math.min(1d, 14400d / Math.max(w, h));
        int width = Math.max(1, (int)(w * scale)), height = Math.max(1, (int)(h * scale));
        int id = offsets.size() + 1;
        object("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + width + " " + height +
            "] /Resources << /XObject << /I " + (id+1) + " 0 R >> >> /Contents " + (id+2) + " 0 R >>\nendobj\n");
        object("<< /Type /XObject /Subtype /Image /Width " + w + " /Height " + h +
            " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length " + data.length + " >>\nstream\n");
        out.write(data);
        position += data.length;
        write("\nendstream\nendobj\n");
        String draw = "q " + width + " 0 0 " + height + " 0 0 cm /I Do Q\n";
        object("<< /Length " + draw.length() + " >>\nstream\n" + draw + "endstream\nendobj\n");
    }

    private void render(Consumer<String> progress) throws IOException {
        write("%PDF-1.4\n");
        object("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) kids.append(i*3+3).append(" 0 R ");
        object("<< /Type /Pages /Count " + pages.size() + " /Kids [" + kids + "] >>\nendobj\n");
        for (int i = 0; i < pages.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            progress.accept("第 " + (i+1) + " / " + pages.size() + " 页");
            image(Classroom.download(pages.get(i).path), i+1);
        }
        long start = position;
        int size = offsets.size() + 1;
        write("xref\n0 " + size + "\n0000000000 65535 f \n");
        for (long offset : offsets) write(String.format(Locale.ROOT, "%010d 00000 n \n", offset));
        write("trailer\n<< /Size " + size + " /Root 1 0 R >>\nstartxref\n" + start + "\n%%EOF\n");
    }

    Uri save(ContentResolver resolver, String title, Consumer<String> progress) throws IOException {
        return saveFile(resolver,title,".pdf","application/pdf",file -> {
            out = file;
            render(progress);
        });
    }

    interface Writer { void write(OutputStream stream) throws IOException; }

    static Uri saveFile(ContentResolver resolver, String title, String extension, String mime, Writer writer) throws IOException {
        String name = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.isEmpty()) name = "课堂板书";
        if (name.length() > 62) name = name.substring(0, 62);
        ContentValues meta = new ContentValues();
        meta.put(MediaStore.MediaColumns.DISPLAY_NAME, name + extension);
        meta.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        meta.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/爱问云助手");
        meta.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, meta);
        if (uri == null) throw new Classroom.Problem("无法新建 "+extension);
        boolean success = false;
        try {
            try (OutputStream file = new BufferedOutputStream(Objects.requireNonNull(resolver.openOutputStream(uri)))) {
                writer.write(file);
            }
            meta.clear();
            meta.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, meta, null, null) != 1) throw new Classroom.Problem("无法保存 "+extension);
            success = true;
            return uri;
        } finally {
            if (!success) resolver.delete(uri, null, null);
        }
    }
}
