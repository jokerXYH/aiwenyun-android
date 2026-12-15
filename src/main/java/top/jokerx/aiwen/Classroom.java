package top.jokerx.aiwen;

import android.os.Build;
import org.json.*;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class Classroom {
    private static final String HOST = "https://www.aiwenyun.cn/";
    private static final String VERSION = "5.74.1065";
    private static final Pattern SAFE_MSG = Pattern.compile("[\\u4e00-\\u9fff，。！、：\\s0-9（）]{1,64}");
    private volatile String token;
    private final Map<String,JSONObject> locations = new ConcurrentHashMap<>();
    String teacher, org;
    private long orgId;
    private boolean canUpload;
    private final Set<String> sent = ConcurrentHashMap.newKeySet();
    static class Problem extends IOException {
        Problem(String message) { super(message); }
    }
    static class Expired extends Problem {
        Expired() { super("登录已失效，请重新登录"); }
    }

    static class Lesson {
        String title;
        final String id, recordId, longDesc, direct, cover;
        final String teacherName;
        final Object location;
        final boolean editable;
        final long date, live, orgId;
        final String blocked;
        boolean uploaded, uncertain;
        String group = "";
        Lesson(JSONObject row, Classroom account) {
            JSONObject file = row.optJSONObject("fileCommon");
            if (file == null) file = new JSONObject();
            String fileId = row.optString("fileId", "");
            id = fileId.isEmpty() || fileId.equals("null") ? file.optString("_id", "") : fileId;
            title = row.optString("shortDesc", "未命名课堂");
            recordId = row.optString("_id","");
            teacherName = row.optString("teacherName","");
            longDesc = row.optString("longDesc","");
            direct = row.optString("imgUrl", "");
            cover = file.optString("cover", "");
            location = file.opt("locationPath");
            date = file.optLong("createTime", row.optLong("createTime"));
            live = row.optLong("liveclass");
            orgId = row.optLong("orgId",file.optLong("orgId"));
            String reason = !account.canUpload ? "当前身份不可操作"
                : orgId <= 0 || account.orgId <= 0 ? "缺少机构信息"
                : orgId != account.orgId ? "所属机构不同"
                : fileId.isEmpty() || fileId.equals("null") ? "缺少课堂编号" : "";
            editable = reason.isEmpty();
            uploaded = file.optBoolean("uploadToOrg") || file.optInt("uploadToOrg") == 1
                || account.sent.contains(id);
            blocked = editable && (row.optInt("recordOption") & 1) != 0 ? "替换课堂不可上传" : reason;
        }
        boolean ready() { return blocked.isEmpty() && !uploaded && !uncertain; }
        String label() { return teacherName.isEmpty() ? title : title+"（"+teacherName+"）"; }
    }

    private static byte[] read(InputStream source, int limit, int contentLength) throws IOException {
        try (PushbackInputStream in = new PushbackInputStream(source, 2)) {
            int b1 = in.read();
            if (b1 == -1) return new byte[0];
            int b2 = in.read();
            boolean gzip = b1 == 31 && b2 == 139;
            if (b2 != -1) in.unread(b2);
            in.unread(b1);
            int initial = contentLength > 0 && contentLength <= limit
                ? (gzip ? Math.min(limit, Math.max(contentLength * 2, 16384)) : contentLength)
                : 16384;
            try (InputStream data = gzip ? new GZIPInputStream(in, 16384) : in) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(initial);
                byte[] buf = new byte[32768];
                for (int n; (n = data.read(buf)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if (bytes.size() + n > limit) throw new Problem("文件过大，请在电脑上导出");
                    bytes.write(buf, 0, n);
                }
                return bytes.toByteArray();
            }
        }
    }

    private static void drainQuietly(InputStream stream) {
        if (stream == null) return;
        try (InputStream in = stream) {
            byte[] buf = new byte[4096];
            while (in.read(buf) != -1) {
                if (Thread.currentThread().isInterrupted()) break;
            }
        } catch (IOException ignored) {}
    }

    static HttpsURLConnection connect(String url) throws IOException {
        URL u = new URL(url);
        if (!"https".equals(u.getProtocol()) || u.getUserInfo() != null) throw new Problem("资源地址无效");
        HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(45000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setRequestProperty("Connection", "keep-alive");
        return c;
    }

    static byte[] download(String url) throws IOException {
        for (int i = 0; i < 4; i++) {
            HttpsURLConnection c = connect(url);
            boolean keepAlive = false;
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    url = new URL(c.getURL(), c.getHeaderField("Location")).toString();
                    drainQuietly(c.getInputStream());
                    keepAlive = true;
                    continue;
                }
                if (code != 200) {
                    drainQuietly(c.getErrorStream());
                    throw new Problem("板书下载失败（HTTP " + code + "）");
                }
                byte[] body = read(c.getInputStream(), 32 * 1024 * 1024, c.getContentLength());
                // 正常读完并关闭输入流后保留底层连接给 Android Keep-Alive 连接池复用
                keepAlive = true;
                return body;
            } finally {
                if (!keepAlive) c.disconnect();
            }
        }
        throw new Problem("板书地址跳转过多");
    }

    private JSONObject post(String path, JSONObject body) throws Exception {
        boolean login = path.equals("custom/usr/doLogin");
        String currentToken = token;
        if (!login && currentToken == null) throw new Expired();
        HttpsURLConnection c = connect(HOST + path);
        boolean keepAlive = false;
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("access-token", login ? "previewToken" : currentToken);
            c.setRequestProperty("platform", "ai");
            c.setRequestProperty("device", "android");
            c.setRequestProperty("version", VERSION);
            c.setRequestProperty("plaso-requestid", UUID.randomUUID().toString().replace("-", ""));
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            int status = c.getResponseCode();
            if (!login && status == 401) {
                drainQuietly(c.getErrorStream());
                throw new Expired();
            }
            if (status != 200) {
                drainQuietly(c.getErrorStream());
                throw new Problem("请求失败（HTTP " + status + "）");
            }
            byte[] raw = read(c.getInputStream(), 8388608, c.getContentLength());
            keepAlive = true;
            JSONObject result = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            boolean writing = path.endsWith("/uploadToOrg") || path.endsWith("/updateRecord") || path.endsWith("/updateFile");
            int code = result.optInt("code", !result.has("code") && result.has("obj") && !writing ? 0 : -1);
            if (!login && code == 2) throw new Expired();
            if (code != 0) {
                String msg = result.optString("msg", "");
                if (!SAFE_MSG.matcher(msg).matches())
                    msg = login ? "登录失败，请检查账号、密码和验证要求" : "平台未确认操作";
                throw new Problem(msg + "（" + code + "）");
            }
            if (result.optJSONArray("obj") != null) return new JSONObject().put("list", result.getJSONArray("obj"));
            JSONObject obj = result.optJSONObject("obj");
            return obj == null ? new JSONObject() : obj;
        } finally {
            if (!keepAlive) c.disconnect();
        }
    }

    static String passwordDigest(String password) throws Exception {
        StringBuilder digest = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(password.getBytes(StandardCharsets.UTF_8)))
            digest.append(String.format(Locale.ROOT, "%02x", b & 255));
        return digest.toString();
    }

    void login(String name, String digest, String device) throws Exception {
        String os = "Android " + Build.VERSION.RELEASE;
        JSONObject user = post("custom/usr/doLogin", new JSONObject().put("name", name)
            .put("rawName", name).put("loginName", name).put("role", 0).put("passwd", digest)
            .put("deviceName", Build.MODEL).put("deviceId", device).put("osInfo", os)
            .put("systemInfo", os).put("clientVersion", VERSION).put("version", VERSION));
        String access = user.optString("access_token", user.optString("token", ""));
        if (access.isEmpty() || access.equals("null")) throw new Problem("未收到登录凭证，请检查账号或验证要求");
        if (user.optInt("mytype", 0) != 0) throw new Problem("请使用教师账号");
        JSONObject school = user.optJSONObject("myOrg");
        if (school == null) school = new JSONObject();
        orgId = user.optLong("org_id");
        if (orgId <= 0) orgId = school.optLong("id",user.optLong("myOrgId",user.optLong("orgId")));
        org = school.optString("shortName", school.optString("name", ""));
        if (org.isEmpty()) org = "机构 " + orgId;
        teacher = user.optString("name", name);
        canUpload = user.optInt("userType", -1) != 302
            && (user.optInt("mytype", -1) == 0 || user.optInt("userType", -1) == 0);
        token = access;
    }

    JSONObject snapshot() throws JSONException {
        return new JSONObject().put("token",token).put("teacher",teacher).put("org",org)
            .put("orgId",orgId).put("canUpload",canUpload);
    }

    static Classroom restore(JSONObject data) {
        if (data == null || data.optString("token").isEmpty() || data.isNull("token")) return null;
        Classroom session = new Classroom();
        session.token = data.optString("token");
        session.teacher = data.optString("teacher");
        session.org = data.optString("org");
        session.orgId = data.optLong("orgId");
        session.canUpload = data.optBoolean("canUpload");
        return session;
    }

    private static Exception unwrap(ExecutionException e) {
        Throwable cause = e.getCause();
        return cause instanceof Exception ? (Exception) cause : new IOException(cause);
    }

    private JSONObject listPage(long from, long to, int index) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        return post("liveclassgo/api/v1/history/listRecord", new JSONObject()
            .put("dateFrom", from).put("dateTo", to).put("indexStart", index)
            .put("pageSize", 50).put("groupId", JSONObject.NULL).put("xx", ""));
    }

    List<Lesson> list(long from, long to) throws Exception {
        List<Lesson> rows = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        JSONObject first = listPage(from, to, 0);
        JSONArray firstItems = first.getJSONArray("list");
        for (int i = 0; i < firstItems.length(); i++) {
            Lesson lesson = new Lesson(firstItems.getJSONObject(i), this);
            if (lesson.id.isEmpty() || ids.add(lesson.id)) rows.add(lesson);
        }
        int total = first.optInt("total", -1);
        if (firstItems.length() == 50 && (total < 0 || total > 50)) {
            if (total > 10000) throw new Problem("课堂太多，请缩小日期范围");
            if (total > 50) {
                // 已知总条数时并发拉取剩余分页，大幅缩短长日期范围读取耗时
                List<Integer> offsets = new ArrayList<>();
                for (int index = 50; index < total; index += 50) offsets.add(index);
                int threads = Math.min(3, offsets.size());
                if (threads <= 1) {
                    JSONArray items = listPage(from, to, offsets.get(0)).getJSONArray("list");
                    for (int i = 0; i < items.length(); i++) {
                        Lesson lesson = new Lesson(items.getJSONObject(i), this);
                        if (lesson.id.isEmpty() || ids.add(lesson.id)) rows.add(lesson);
                    }
                } else {
                    ExecutorService pool = Executors.newFixedThreadPool(threads);
                    List<Future<JSONArray>> futures = new ArrayList<>(offsets.size());
                    try {
                        for (int offset : offsets)
                            futures.add(pool.submit(() -> listPage(from, to, offset).getJSONArray("list")));
                        for (Future<JSONArray> future : futures) {
                            JSONArray items;
                            try { items = future.get(); }
                            catch (ExecutionException e) { throw unwrap(e); }
                            for (int i = 0; i < items.length(); i++) {
                                Lesson lesson = new Lesson(items.getJSONObject(i), this);
                                if (lesson.id.isEmpty() || ids.add(lesson.id)) rows.add(lesson);
                            }
                        }
                    } finally {
                        for (Future<?> f : futures) f.cancel(true);
                        pool.shutdownNow();
                    }
                }
            } else {
                // 服务端未返回 total 时沿用串行翻页兜底
                for (int index = 50; ; index += 50) {
                    if (index >= 10000) throw new Problem("课堂太多，请缩小日期范围");
                    JSONObject page = listPage(from, to, index);
                    JSONArray items = page.getJSONArray("list");
                    for (int i = 0; i < items.length(); i++) {
                        Lesson lesson = new Lesson(items.getJSONObject(i), this);
                        if (lesson.id.isEmpty() || ids.add(lesson.id)) rows.add(lesson);
                    }
                    if (items.length() < 50 || index + 50 >= page.optInt("total", Integer.MAX_VALUE)) break;
                }
            }
        }
        rows.sort((a,b) -> Long.compare(b.date, a.date));
        return rows;
    }

    private void applyGroups(JSONObject obj, Map<Long, List<Lesson>> byClass) throws JSONException {
        JSONArray info = obj.has("list") ? obj.optJSONArray("list") : obj.toJSONArray(obj.names());
        if (info == null) return;
        for (int j = 0; j < info.length(); j++) {
            JSONObject item = info.optJSONObject(j);
            if (item == null) continue;
            List<Lesson> lessons = byClass.get(item.optLong("id"));
            if (lessons == null) continue;
            Object g = item.opt("groups");
            if (g instanceof JSONObject) g = ((JSONObject)g).toJSONArray(((JSONObject)g).names());
            if (!(g instanceof JSONArray)) continue;
            Set<String> names = new LinkedHashSet<>();
            JSONArray groups = (JSONArray)g;
            for (int k = 0; k < groups.length(); k++) {
                JSONObject group = groups.optJSONObject(k);
                String label = group == null ? groups.optString(k,"") : group.optString("groupName", group.optString("name"));
                if (!label.isEmpty()) names.add(label);
            }
            String joined = String.join("、", names);
            for (Lesson l : lessons) l.group = joined;
        }
    }

    void groups(List<Lesson> rows) throws Exception {
        Map<Long, List<Lesson>> byClass = new LinkedHashMap<>();
        for (Lesson lesson : rows) if (lesson.live > 0)
            byClass.computeIfAbsent(lesson.live, k -> new ArrayList<>()).add(lesson);
        List<Long> keys = new ArrayList<>(byClass.keySet());
        if (keys.isEmpty()) return;
        List<JSONArray> chunks = new ArrayList<>();
        for (int i = 0; i < keys.size(); i += 50)
            chunks.add(new JSONArray(keys.subList(i, Math.min(i + 50, keys.size()))));
        if (chunks.size() == 1) {
            applyGroups(post("gt/servlet/liveClass/liveInfo", new JSONObject().put("ids", chunks.get(0))), byClass);
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(3, chunks.size()));
        List<Future<JSONObject>> futures = new ArrayList<>(chunks.size());
        try {
            for (JSONArray ids : chunks)
                futures.add(pool.submit(() -> post("gt/servlet/liveClass/liveInfo", new JSONObject().put("ids", ids))));
            for (Future<JSONObject> future : futures) {
                try { applyGroups(future.get(), byClass); }
                catch (ExecutionException e) { throw unwrap(e); }
            }
        } finally {
            for (Future<?> f : futures) f.cancel(true);
            pool.shutdownNow();
        }
    }

    void upload(Lesson lesson) throws Exception {
        if (!lesson.ready()) throw new Problem(lesson.blocked.isEmpty() ? "请刷新上传状态" : lesson.blocked);
        lesson.uncertain = true;
        post("yxt/servlet/bigDir/uploadToOrg", new JSONObject().put("orgId", lesson.orgId)
            .put("fileId", lesson.id).put("tag", new JSONArray()).put("record", 1));
        sent.add(lesson.id);
        lesson.uploaded = true;
        lesson.uncertain = false;
    }

    byte[] cover(Lesson lesson) throws Exception {
        if (lesson.direct.startsWith("https://")) return download(lesson.direct);
        if (lesson.cover.startsWith("https://")) return download(lesson.cover);
        if (lesson.location == null || lesson.location == JSONObject.NULL || lesson.cover.isEmpty()) return null;
        String key = lesson.location.toString();
        JSONObject loc = locations.get(key);
        if (loc == null) {
            JSONObject result = post("yxt/servlet/file/nc/getLocationPathInfo",new JSONObject()
                .put("ids",new JSONArray().put(lesson.location)));
            loc = result.has("path") ? result : result.optJSONObject(key);
            JSONArray list = result.optJSONArray("list");
            if (loc == null && list != null) loc = list.optJSONObject(0);
            if (loc == null || !loc.has("path")) return null;
            locations.put(key,loc);
        }
        return download(CoverStore.address(loc,lesson.cover));
    }

    void edit(Lesson lesson, String title, byte[] image) throws Exception {
        if (!lesson.editable) throw new Problem("当前账号无编辑权限");
        if (!title.equals(lesson.title) && (lesson.recordId.isEmpty() || lesson.recordId.equals("null")))
            throw new Problem("缺少课堂编号，无法修改标题");
        if (image != null) {
            JSONObject ticket = post("yxt/servlet/sts/uploadToken",new JSONObject().put("id","temp"));
            String path = CoverStore.put(ticket.getJSONObject("stsToken"),image);
            post("yxt/servlet/bigDir/updateFile",new JSONObject().put("fileId",lesson.id)
                .put("location",path).put("uploadToken",ticket.getString("uploadToken")).put("type",3));
        }
        if (!title.equals(lesson.title)) {
            try {
                post("yxt/servlet/record/updateRecord",new JSONObject().put("recordId",lesson.recordId)
                    .put("shortDesc",title).put("longDesc",lesson.longDesc));
                lesson.title = title;
            } catch (Exception error) {
                if (image != null) throw new Problem("封面已保存，标题修改未确认，请刷新核对");
                throw error;
            }
        }
    }

    JSONObject board(Lesson lesson) throws Exception {
        if (lesson.id.isEmpty()) throw new Problem("缺少课堂文件编号");
        JSONObject sign = post("yxt/servlet/sign/getBsSign", new JSONObject()
            .put("fileCommonId", lesson.id).put("genBsType", 0));
        String signature = sign.getString("signature");
        sign.remove("signature");
        sign.put("signature", signature);
        for (int wait : new int[]{0, 2500, 4000, 6000, 8000, 10000, 12000}) {
            Thread.sleep(wait);
            JSONObject info = post("upime/bs/genBs", sign);
            if (info.optInt("status") == 2) {
                JSONObject data = new JSONObject(new String(download(info.getString("url")), StandardCharsets.UTF_8));
                return data.put("pathprefix", info.optString("pathprefix"));
            }
        }
        throw new Problem("板书仍在生成，请稍后重试");
    }
}
