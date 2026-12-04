package com.albumtostory.android;

import android.content.Context;
import android.net.Uri;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;

final class StoryApi {
    static final class HttpFailure extends IOException {
        final int status;
        HttpFailure(int status, String message) { super(message); this.status = status; }
    }
    private final URI origin;
    private final String token;

    StoryApi(String address, String token) {
        URI uri = URI.create(address.trim());
        boolean loopback = "127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null ||
            (!"https".equalsIgnoreCase(uri.getScheme()) && !(loopback && "http".equalsIgnoreCase(uri.getScheme()))) ||
            !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("请输入 HTTPS 服务地址，或 USB 调试用的本机地址。");
        }
        this.origin = uri;
        if (!token.trim().matches("[!-~]{32,256}")) throw new IllegalArgumentException("请输入私有素材库访问密钥。");
        this.token = token.trim();
    }

    JSONObject get(String path) throws Exception {
        return request(path, null, 0, null);
    }

    JSONObject post(String path, JSONObject value) throws Exception {
        byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        try (InputStream input = new java.io.ByteArrayInputStream(bytes)) {
            return request(path, "application/json", bytes.length, input);
        }
    }

    void downloadUpdate(AppUpdate.Release release, File file) throws Exception {
        HttpURLConnection conn = connect("/updates/apk?v=" + release.code(), 30_000);
        try {
            int status = conn.getResponseCode();
            if (status == 409) throw new IOException("版本已变动，请重新检查更新。");
            if (status != 200 || conn.getContentLengthLong() != release.size())
                throw new IOException("安装包暂时无法下载。");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = conn.getInputStream();
                 DigestOutputStream output = new DigestOutputStream(new FileOutputStream(file), digest)) {
                copy(input, output, release.size());
            }
            StringBuilder hash = new StringBuilder();
            for (byte value : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            if (file.length() != release.size() || !hash.toString().equals(release.sha256()))
                throw new IOException("安装包完整性校验失败，请重新下载。");
        } finally { conn.disconnect(); }
    }

    JSONObject upload(Context context, Uri uri) throws Exception {
        String type = context.getContentResolver().getType(uri);
        if (!Arrays.asList("image/jpeg", "image/png", "image/webp", "video/mp4").contains(type)) {
            throw new IOException("请使用 JPEG、PNG、WebP 或 MP4。");
        }
        int limit = ("video/mp4".equals(type) ? 64 : 12) * 1024 * 1024;
        File file = File.createTempFile("story-upload-", ".bin", context.getCacheDir());
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(file)) {
                if (input == null) throw new IOException("照片或视频无法打开。");
                copy(input, output, limit);
            }
            if (file.length() == 0) throw new IOException("素材文件为空。");
            try (FileInputStream input = new FileInputStream(file)) {
                return request("/media", type, (int) file.length(), input);
            }
        } finally { file.delete(); }
    }

    private HttpURLConnection connect(String path, int readTimeout) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) origin.resolve(path).toURL().openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(readTimeout);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        return conn;
    }

    private JSONObject request(String path, String type, int size, InputStream input) throws Exception {
        int readTimeout = switch (path) {
            case "/places/nearby", "/updates/latest", "/oauth/status" -> 9_000;
            default -> 110_000;
        };
        HttpURLConnection conn = connect(path, readTimeout);
        conn.setRequestProperty("Accept", "application/json");
        try {
            if (input != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", type);
                conn.setFixedLengthStreamingMode(size);
                try (OutputStream output = conn.getOutputStream()) { copy(input, output, size); }
            }
            int status = conn.getResponseCode();
            boolean ok = status >= 200 && status < 300;
            try (InputStream stream = ok ? conn.getInputStream() : conn.getErrorStream()) {
                if (stream == null) throw new IOException("服务器返回 HTTP " + status);
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                copy(stream, output, 128 * 1024);
                JSONObject value;
                try { value = new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8)); }
                catch (Exception error) { throw new IOException("服务器返回 HTTP " + status); }
                if (!ok) throw new HttpFailure(status, value.optString("error", "服务器返回 HTTP " + status));
                return value;
            }
        } finally { conn.disconnect(); }
    }

    private static void copy(InputStream input, OutputStream output, int limit) throws IOException {
        byte[] buffer = new byte[32_768];
        int count, seen = 0;
        while ((count = input.read(buffer)) != -1) {
            seen += count;
            if (seen > limit) throw new IOException("文件超出试用版的大小上限。");
            output.write(buffer, 0, count);
        }
    }
}
