package top.jokerx.aiwen;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ExecutorService;
import javax.net.ssl.HttpsURLConnection;

public final class UpdateProvider extends ContentProvider {
    private static final String BASE = "https://jokerx.top/downloads/aiwenyun/android/";
    private static final String APK = "application/vnd.android.package-archive";
    private static final Uri URI = Uri.parse("content://" + BuildConfig.APPLICATION_ID + ".update/assistant.apk");
    private static File file(Context c) { return new File(c.getCacheDir(),"assistant.apk"); }
    public boolean onCreate() { return true; }
    public String getType(Uri uri) { return URI.equals(uri) ? APK : null; }
    public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    public int delete(Uri u,String s,String[] args) { throw new UnsupportedOperationException(); }
    public int update(Uri u,ContentValues v,String s,String[] args) { throw new UnsupportedOperationException(); }
    public Cursor query(Uri uri, String[] projection, String sel, String[] args, String order) {
        if (!URI.equals(uri)) return null;
        MatrixCursor row = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE});
        row.addRow(new Object[]{"assistant.apk", file(getContext()).length()});
        return row;
    }
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!URI.equals(uri) || !"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static void get(String path, OutputStream out, long limit) throws IOException {
        HttpsURLConnection conn = (HttpsURLConnection)new URL(BASE + path).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(20000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        try {
            if (conn.getResponseCode() != 200) throw new IOException();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[16384];
                for(int n; (n=in.read(buf))!=-1;) {
                    if ((limit-=n)<0 || Thread.currentThread().isInterrupted()) throw new IOException();
                    out.write(buf,0,n);
                }
            }
        } finally { conn.disconnect(); }
    }

    static final class Updates {
        private final Activity activity;
        private final ExecutorService executor;
        private boolean running, permissionPending;
        private JSONObject version;

        Updates(Activity activity, ExecutorService executor) {
            this.activity=activity;
            this.executor=executor;
        }
        private void toast(String msg) { Toast.makeText(activity,msg,Toast.LENGTH_LONG).show(); }
        private void ui(Runnable task) {
            activity.runOnUiThread(() -> {
                if (!activity.isDestroyed() && !activity.isFinishing()) task.run();
            });
        }
        void check(boolean manual) {
            if (running) { if (manual) toast("更新检查或下载正在进行"); return; }
            running=true;
            if (manual) toast("正在检查更新…");
            executor.execute(() -> {
                try {
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    get("version.js?t="+System.currentTimeMillis(),out,16384);
                    String manifest=out.toString("UTF-8").trim();
                    String prefix="window.AiwenAndroid=";
                    if (!manifest.startsWith(prefix) || !manifest.endsWith(";")) throw new IOException();
                    JSONObject data=new JSONObject(manifest.substring(prefix.length(),manifest.length()-1));
                    int code=data.getInt("versionCode");
                    String name=data.getString("versionName");
                    if (!name.matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                        || !data.getString("sha256").matches("[a-fA-F0-9]{64}")
                        || !data.getString("apk").equals("aiwenyun-"+name+".apk")) throw new IOException();
                    ui(() -> {
                        running=false;
                        if (code <= BuildConfig.VERSION_CODE) {
                            if (manual) toast("已是最新版本 v"+BuildConfig.VERSION_NAME);
                            return;
                        }
                        new AlertDialog.Builder(activity).setTitle("发现新版本 v"+name)
                            .setMessage(data.optString("notes")+"\n\n将从 jokerx.top 下载，校验通过后由系统安装。")
                            .setNegativeButton("稍后",null)
                            .setPositiveButton("下载更新",(d,w) -> {
                                version=data;
                                download();
                            }).show();
                    });
                } catch (Exception e) {
                    ui(() -> { running=false; if(manual) toast("更新检查失败，请稍后再试"); });
                }
            });
        }
        private void verify(File apk) throws Exception {
            if (apk.length()!=version.getLong("size")) throw new IOException();
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            try (InputStream in=new FileInputStream(apk)) {
                byte[] buf=new byte[16384];
                for (int n; (n=in.read(buf))!=-1;) md.update(buf,0,n);
            }
            StringBuilder hex=new StringBuilder();
            for (byte b:md.digest()) hex.append(String.format(Locale.ROOT,"%02x",b&255));
            if (!hex.toString().equalsIgnoreCase(version.getString("sha256"))) throw new IOException();
            PackageManager pm=activity.getPackageManager();
            PackageInfo self=pm.getPackageInfo(activity.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo other=pm.getPackageArchiveInfo(apk.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
            if (other==null || !self.packageName.equals(other.packageName)
                    || other.getLongVersionCode()<=self.getLongVersionCode()
                    || other.getLongVersionCode()!=version.getLong("versionCode")
                    || !version.getString("versionName").equals(other.versionName)
                    || !Arrays.equals(self.signingInfo.getApkContentsSigners(),other.signingInfo.getApkContentsSigners()))
                throw new IOException();
        }
        private void download() {
            running=true;
            toast("正在下载更新…");
            executor.execute(() -> {
                File dest=file(activity);
                File tmp=new File(activity.getCacheDir(),"assistant.part");
                try {
                    try (FileOutputStream out=new FileOutputStream(tmp)) {
                        get(version.getString("apk"),out,64L*1024*1024);
                    }
                    if (!tmp.renameTo(dest)) throw new IOException();
                    verify(dest);
                    ui(() -> { running=false; install(); });
                } catch (Exception e) {
                    tmp.delete();
                    dest.delete();
                    ui(() -> { running=false; toast("下载或签名校验失败，安装已取消"); });
                }
            });
        }
        void resume() {
            if (!permissionPending) return;
            permissionPending=false;
            if (activity.getPackageManager().canRequestPackageInstalls()) install();
            else toast("未允许安装更新，可稍后重新检查");
        }
        private void install() {
            try {
                if (!activity.getPackageManager().canRequestPackageInstalls()) {
                    permissionPending=true;
                    activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+activity.getPackageName())));
                } else {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(URI,APK)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                }
            } catch (RuntimeException e) { permissionPending=false; toast("无法打开系统安装程序"); }
        }
    }
}
