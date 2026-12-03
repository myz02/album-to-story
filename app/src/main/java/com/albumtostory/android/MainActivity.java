package com.albumtostory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.util.Size;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int ALBUM_PERMISSION = 12;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private LinearLayout inbox;
    private TextView status;
    private boolean scanning;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(StoryUi.PAPER);
        LinearLayout page = StoryUi.column(this);
        StoryUi.insets(this, scroll, page);
        scroll.addView(page);
        setContentView(scroll);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView brand = StoryUi.text(this, "相册日记", 16, StoryUi.INK, true);
        bar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));
        Button settings = StoryUi.button(this, "账号与同步", false, () ->
            startActivity(new Intent(this, CloudActivity.class).putExtra("settings", true)));
        bar.addView(settings, new LinearLayout.LayoutParams(-2, -2));
        page.addView(bar);

        LinearLayout cover = StoryUi.column(this);
        cover.setPadding(0, StoryUi.dp(this, 14), 0, StoryUi.dp(this, 5));
        cover.addView(StoryUi.text(this, "待审草稿", 35, StoryUi.INK, true));
        page.addView(cover);
        status = StoryUi.text(this, "", 14, StoryUi.FADE, false);
        page.addView(status);
        inbox = StoryUi.column(this);
        page.addView(inbox);
    }
    @Override protected void onResume() {
        super.onResume();
        AlbumJob.followSettings(this);
        refresh();
    }
    private void refresh() {
        if (scanning) return;
        inbox.removeAllViews();
        if (!AutoAlbum.hasAccess(this)) {
            status.setText("先开启相册访问，App 就能自动整理最近 14 天的拍摄内容。");
            inbox.addView(StoryUi.button(this, "开启相册访问", true, this::askPermission));
            return;
        }
        scanning = true;
        status.setText("正在整理最近的拍摄…");
        work.execute(() -> {
            List<AutoAlbum.Event> events = AutoAlbum.scan(getApplicationContext());
            runOnUiThread(() -> { if (!isDestroyed()) show(events); });
            if (unmetered()) AutoAlbum.prepare(getApplicationContext(), events);
            runOnUiThread(() -> {
                scanning = false;
                if (!isDestroyed() && AutoAlbum.hasAccess(this)) show(events);
            });
        });
    }
    private boolean unmetered() {
        android.net.ConnectivityManager network = getSystemService(android.net.ConnectivityManager.class);
        return network != null && !network.isActiveNetworkMetered();
    }
    private void askPermission() {
        new AlertDialog.Builder(this).setTitle("自动整理相册")
            .setMessage("允许 App 读取最近的拍摄日期和照片内已有的位置，用来整理待审草稿。可以只授权一部分照片。App 不请求实时定位。")
            .setNegativeButton("暂不", null).setPositiveButton("继续",
                (d, w) -> requestPermissions(AutoAlbum.permissions(), ALBUM_PERMISSION)).show();
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == ALBUM_PERMISSION) refresh();
    }
    private void show(List<AutoAlbum.Event> events) {
        inbox.removeAllViews();
        boolean automatic = StorySettings.get(this).getBoolean("autoCloud", false);
        status.setText(events.isEmpty() ? "还没有发现可整理的相册记录。" :
            "最近 14 天  ·  " + events.size() + " 组" + (automatic ? "  ·  Wi‑Fi 自动准备" : "  ·  本机预览"));
        for (AutoAlbum.Event event : events) inbox.addView(card(event));
        inbox.addView(StoryUi.button(this, "刷新草稿", false, this::refresh));
        if (Build.VERSION.SDK_INT >= 34) inbox.addView(StoryUi.button(this, "调整相册权限", false, this::askPermission));
    }
    private View card(AutoAlbum.Event event) {
        JSONObject saved = AutoAlbum.saved(this, event);
        LinearLayout cell = StoryUi.column(this);
        cell.setBackground(StoryUi.outlined(this, StoryUi.WHITE, StoryUi.BORDER, 15));
        int padding = StoryUi.dp(this, 12);
        cell.setPadding(padding, padding, padding, padding);
        LinearLayout.LayoutParams cardSize = new LinearLayout.LayoutParams(-1, -2);
        cardSize.bottomMargin = StoryUi.dp(this, 13);
        cell.setLayoutParams(cardSize);
        String title = !event.attraction().isEmpty() ? event.attraction() + "附近" : saved.optString("title", "出行候选");
        LinearLayout metadata = new LinearLayout(this);
        metadata.setGravity(android.view.Gravity.CENTER_VERTICAL);
        metadata.addView(StoryUi.text(this, event.date().toString(), 12, StoryUi.FADE, false),
            new LinearLayout.LayoutParams(0, -2, 1f));
        boolean recognized = saved.optBoolean("recognized");
        metadata.addView(StoryUi.pill(this, recognized ? "待审核" : "信息待确认",
            recognized ? StoryUi.SEA_MIST : StoryUi.SURFACE));
        LinearLayout film = new LinearLayout(this);
        film.setOrientation(LinearLayout.HORIZONTAL);
        int height = StoryUi.dp(this, 148);
        if (!event.picks().isEmpty()) {
            film.addView(thumbnail(event.picks().get(0)), new LinearLayout.LayoutParams(0, height, 2.2f));
        }
        if (event.picks().size() > 1) {
            LinearLayout strips = StoryUi.column(this);
            LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, height, 1f);
            side.leftMargin = StoryUi.dp(this, 6);
            film.addView(strips, side);
            for (int i = 1; i < Math.min(3, event.picks().size()); i++) {
                LinearLayout.LayoutParams tile = new LinearLayout.LayoutParams(-1, 0, 1f);
                if (i > 1) tile.topMargin = StoryUi.dp(this, 6);
                strips.addView(thumbnail(event.picks().get(i)), tile);
            }
        }
        cell.addView(film);
        metadata.setPadding(0, StoryUi.dp(this, 8), 0, 0);
        cell.addView(metadata);
        cell.addView(StoryUi.text(this, title, 23, StoryUi.INK, true));
        String summary = saved.optString("caption", "已从 " + event.total() + " 项拍摄中挑出 " + event.picks().size() + " 项。");
        TextView blurb = StoryUi.text(this, summary, 15, StoryUi.FADE, false);
        blurb.setMaxLines(3);
        blurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.addView(blurb);
        cell.addView(StoryUi.button(this, "查看并审批", true, () -> {
            ArrayList<android.net.Uri> media = new ArrayList<>();
            for (AutoAlbum.Asset item : event.picks()) media.add(item.uri());
            Intent next = new Intent(this, CloudActivity.class).putParcelableArrayListExtra("media", media)
                .putExtra("eventState", saved.toString()).putExtra("eventId", event.id())
                .putExtra("localTitle", title).putExtra("localCaption", saved.optString("caption", ""));
            startActivity(next);
        }));
        return cell;
    }
    private ImageView thumbnail(AutoAlbum.Asset asset) {
        ImageView view = new ImageView(this);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackground(StoryUi.background(this, StoryUi.SURFACE, 9));
        view.setClipToOutline(true);
        view.setContentDescription(asset.video() ? "选中的视频封面" : "选中的照片");
        if (Build.VERSION.SDK_INT >= 29) previews.execute(() -> {
            try {
                Bitmap image = getContentResolver().loadThumbnail(asset.uri(), new Size(390, 300), null);
                runOnUiThread(() -> { if (!isDestroyed() && view.isAttachedToWindow()) view.setImageBitmap(image); });
            } catch (Exception ignored) { }
        });
        return view;
    }
    @Override protected void onDestroy() {
        work.shutdownNow();
        previews.shutdownNow();
        super.onDestroy();
    }
}
