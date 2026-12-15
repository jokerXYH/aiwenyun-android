package top.jokerx.aiwen;

import android.content.ContentResolver;
import android.graphics.*;
import android.net.Uri;
import org.json.JSONObject;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

final class CoverStore {
    private static final Pattern VALID_HOST = Pattern.compile("[a-zA-Z0-9.-]+");
    private static final DateTimeFormatter OSS_TIME =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    static Bitmap decode(byte[] data, int width) {
        if (data == null) return null;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data,0,data.length,opt);
        opt.inJustDecodeBounds = false;
        opt.inSampleSize = 1;
        while (Math.max(opt.outWidth,opt.outHeight)/opt.inSampleSize > width*2) opt.inSampleSize *= 2;
        // JPEG 无透明通道，使用 RGB_565 解码可将缩略图内存占用减半并加快解码
        if ("image/jpeg".equals(opt.outMimeType)) opt.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(data,0,data.length,opt);
    }

    static byte[] prepare(ContentResolver resolver, Uri uri) throws Exception {
        Bitmap src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri),(decoder, info, source) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            double scale = Math.min(1d,2400d/Math.max(w,h));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetSize(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));
        });
        Bitmap output = Bitmap.createBitmap(1200,900,Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(output);
            canvas.drawColor(Color.WHITE);
            float scale = Math.min(1200f/src.getWidth(),900f/src.getHeight());
            float w = src.getWidth()*scale/2, h = src.getHeight()*scale/2;
            canvas.drawBitmap(src,null,new RectF(600-w,450-h,600+w,450+h),new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(131072);
            if (!output.compress(Bitmap.CompressFormat.JPEG,94,bytes)) throw new IOException();
            return bytes.toByteArray();
        } finally { src.recycle(); output.recycle(); }
    }

    private static String host(JSONObject loc, String bucket) throws Exception {
        String domain = loc.optString("accelerateDomain","").replaceFirst("^https?://","").replaceFirst("/+$","");
        if (domain.isEmpty() || "null".equals(domain)) {
            String region = loc.getString("region");
            String suffix = loc.optString("domain","aliyuncs.com");
            domain = bucket + "." + (region.startsWith("oss-") || !"aliyuncs.com".equals(suffix) ? "" : "oss-")
                + region + "." + suffix;
        }
        if (!VALID_HOST.matcher(domain).matches()) throw new IOException();
        return domain;
    }
    static String address(JSONObject loc, String name) throws Exception {
        String[] pieces = loc.getString("path").replaceFirst("^/+","").split("/",2);
        String prefix = pieces.length == 2 ? pieces[1].replaceFirst("/+$","")+"/" : "";
        return "https://"+host(loc,pieces[0])+"/"+Uri.encode(prefix+name.replaceFirst("^/+",""),"/");
    }

    private static byte[] mac(byte[] key, String text) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(key,"HmacSHA256"));
        return hmac.doFinal(text.getBytes(UTF_8));
    }
    private static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder();
        for (byte item:bytes) b.append(String.format(Locale.ROOT,"%02x",item & 255));
        return b.toString();
    }
    static String put(JSONObject sts, byte[] data) throws Exception {
        if (!"OSS".equals(sts.getString("provider"))) throw new Classroom.Problem("当前机构的存储服务暂不支持更换封面");
        String bucket = sts.getString("bucket");
        String region = sts.getString("region").replaceFirst("^oss-","");
        String path = sts.getString("uploadPath").replaceFirst("/+$","")+"/"+UUID.randomUUID()+".jpg";
        String key = Uri.encode(path.replaceFirst("^/+",""),"/");
        String timestamp = OSS_TIME.format(Instant.now());
        String day = timestamp.substring(0,8);
        String scope = day+"/"+region+"/oss/aliyun_v4_request";
        TreeMap<String,String> headers = new TreeMap<>();
        headers.put("content-type","image/jpeg");
        headers.put("x-oss-content-sha256","UNSIGNED-PAYLOAD");
        headers.put("x-oss-date",timestamp);
        headers.put("x-oss-object-acl","public-read");
        headers.put("x-oss-security-token",sts.getString("stsToken"));
        StringBuilder canonical = new StringBuilder("PUT\n/"+bucket+"/"+key+"\n\n");
        headers.forEach((name,value) -> canonical.append(name).append(':').append(value).append('\n'));
        canonical.append("\n\nUNSIGNED-PAYLOAD");
        String sign = "OSS4-HMAC-SHA256\n"+timestamp+"\n"+scope+"\n"
            +hex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(UTF_8)));
        byte[] signer = ("aliyun_v4"+sts.getString("accessKeySecret")).getBytes(UTF_8);
        for (String part:scope.split("/")) signer=mac(signer,part);
        String auth = "OSS4-HMAC-SHA256 Credential="+sts.getString("accessKeyId")+"/"+scope
            +",Signature="+hex(mac(signer,sign));
        HttpsURLConnection conn = Classroom.connect("https://"+host(sts,bucket)+"/"+key);
        try {
            conn.setRequestMethod("PUT");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(data.length);
            headers.forEach(conn::setRequestProperty);
            conn.setRequestProperty("Authorization",auth);
            try (OutputStream stream=conn.getOutputStream()) { stream.write(data); }
            if (conn.getResponseCode()!=200) throw new Classroom.Problem("封面上传未成功（HTTP "+conn.getResponseCode()+"）");
            return path;
        } finally { conn.disconnect(); }
    }
}
