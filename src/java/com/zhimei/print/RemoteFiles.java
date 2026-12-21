package com.zhimei.print;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** 仅向固定的 HTTPS 节点读取排序速查和应用版本。绝不上传本地文件或状态。 */
final class RemoteFiles {
    private static final String SITE = "https://120.26.241.127";
    private static final String RELEASES = SITE + "/zhimei-print/";

    private RemoteFiles() {}

    static byte[] guides(String keys) throws IOException {
        return read(SITE + "/yuantian/api/sort-guide/" + keys, 8 * 1024 * 1024);
    }

    static String newer(int installed) throws Exception {
        JSONObject entry = new JSONObject(new String(read(RELEASES + "latest.json", 16384),
                StandardCharsets.UTF_8));
        String version = entry.getString("versionName");
        int code = entry.getInt("versionCode");
        if (!"com.zhimei.print".equals(entry.getString("package"))
                || !validVersion(version) || code <= 0) throw new IOException("版本信息不完整");
        return code > installed ? version : "";
    }

    private static boolean validVersion(String version) {
        return version != null && version.matches("[0-9]{1,6}(\\.[0-9]{1,6}){2}");
    }

    static String download(String version) {
        if (!validVersion(version)) throw new IllegalArgumentException("版本号无效");
        return RELEASES + "ZhimeiPrint-" + version + ".apk";
    }

    private static byte[] read(String url, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException(code == 409 ? "单据已过期或明细待齐" : "HTTP " + code);
            if (connection.getContentLengthLong() > limit) throw new IOException("文件过大");
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    if (out.size() + n > limit) throw new IOException("文件过大");
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
