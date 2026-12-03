package com.albumtostory.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;

final class AppUpdate {
    private static final String FILE = "verified-update.apk";
    static final String MIME = "application/vnd.android.package-archive";
    record Release(int code, String name, int size, String sha256) {
        static Release read(JSONObject data) throws Exception {
            long code = data.getLong("versionCode"), size = data.getLong("size");
            String name = data.getString("versionName"), sha = data.getString("sha256");
            if (code < 1 || code > 2_100_000_000L || size < 1 || size > 128 * 1024 * 1024 ||
                !name.matches("[A-Za-z0-9_.-]{1,32}") || !sha.matches("[a-f0-9]{64}"))
                throw new IOException("更新信息无效。");
            return new Release((int) code, name, (int) size, sha);
        }
    }

    static PackageInfo installed(Context context, int flags) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), flags);
    }

    static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    static File file(Context context) { return new File(context.getCacheDir(), FILE); }

    static Uri uri(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".update/" + FILE);
    }

    private static Signature[] signers(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ?
            (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()) : info.signatures;
    }

    static void download(Context context, StoryApi api, Release release) throws Exception {
        File temporary = File.createTempFile("download-update-", ".apk", context.getCacheDir());
        try {
            api.downloadUpdate(release, temporary);
            int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo app = installed(context, flags);
            PackageInfo update = context.getPackageManager().getPackageArchiveInfo(temporary.getPath(), flags);
            if (update == null || !app.packageName.equals(update.packageName) || version(update) != release.code ||
                !release.name.equals(update.versionName) || version(update) <= version(app))
                throw new IOException("安装包与当前应用不匹配。");
            Signature[] expected = signers(app), actual = signers(update);
            if (expected == null || expected.length == 0 || actual == null ||
                !new HashSet<>(Arrays.asList(expected)).equals(new HashSet<>(Arrays.asList(actual))))
                throw new IOException("安装包签名校验失败。");
            if (!temporary.renameTo(file(context))) throw new IOException("无法保存安装包。");
        } finally { temporary.delete(); }
    }

    static void install(Activity activity) {
        Uri apk = uri(activity);
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(apk, MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri("update", apk));
        activity.startActivity(intent);
    }
}
