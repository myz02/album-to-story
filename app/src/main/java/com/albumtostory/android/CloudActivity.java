package com.albumtostory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CloudActivity extends Activity {
    private static final String[] IDS = {"instagram", "x", "youtube"};
    private static final String[] NAMES = {"Instagram", "X", "YouTube"};
    private static final String[] PRIVACY = {"private", "unlisted", "public"};
    private static final int INSTALL_PERMISSION = 420;
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    private final ExecutorService updateTasks = Executors.newSingleThreadExecutor();
    private final Map<Uri, JSONObject> uploaded = new LinkedHashMap<>();
    private ArrayList<Uri> chosen;
    private EditText address, secret, title, text;
    private TextView status, accounts, inventory;
    private Spinner target, visibility, audience;
    private StoryApi api;
    private String lastDraft, lastPlatform, draftSignature;
    private boolean busy, returningFromLogin;
    private boolean settingsPage;
    private String eventId;
    private AppUpdate.Release pendingUpdate;
    private boolean openingUploadStarted, updating;
    private LinearLayout connection;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        chosen = getIntent().getParcelableArrayListExtra("media");
        if (chosen == null) chosen = new ArrayList<>();
        settingsPage = getIntent().getBooleanExtra("settings", false);
        eventId = getIntent().getStringExtra("eventId");
        api = StorySettings.api(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(StoryUi.PAPER);
        LinearLayout content = StoryUi.column(this);
        StoryUi.insets(this, scroll, content);
        scroll.addView(content);
        setContentView(scroll);
        TextView heading = StoryUi.text(this, settingsPage ? "账号与同步" : "审核草稿", 32, StoryUi.INK, true);
        heading.setPadding(0, dp(9), 0, dp(5));
        content.addView(heading);
        status = label(api == null ? "尚未连接私有素材库。" : "素材库已连接。", 14);
        content.addView(status);

        connection = StoryUi.column(this);
        content.addView(connection);
        connection.addView(label("首次连接云端", 19));
        address = field("华为云 HTTPS 地址", false);
        String savedAddress = StorySettings.get(this).getString("address", "");
        address.setText(DefaultCloud.ADDRESS.isEmpty() ? savedAddress : DefaultCloud.ADDRESS);
        secret = field("素材库访问密钥", false);
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setSaveEnabled(false);
        if (DefaultCloud.ADDRESS.isEmpty() || (!savedAddress.isEmpty() && !savedAddress.equals(DefaultCloud.ADDRESS))) {
            connection.addView(address);
        }
        connection.addView(secret);
        connection.addView(button("连接一次", () -> connect(connection)));
        if (api != null || !settingsPage) connection.setVisibility(android.view.View.GONE);

        if (settingsPage) {
            if (api != null) content.addView(button("修改素材库连接", () -> connection.setVisibility(android.view.View.VISIBLE)));
            renderSettings(content);
            if (api != null) refreshAccounts();
            return;
        }
        if (api == null) content.addView(button("连接华为云后自动上传", this::openSettings));

        content.addView(label("本次分享素材", 19));
        inventory = label("本次选中 " + chosen.size() + " 项。请为本次发布选同一类素材。", 14);
        content.addView(inventory);
        addThumbnails(content);
        LinearLayout manual = StoryUi.column(this);
        manual.addView(button("上传本次素材", this::askUpload));
        manual.addView(button("识别照片并写草稿", this::askVision));
        content.addView(manual);
        title = field("草稿标题", false);
        text = field("分享文案", true);
        title.setText(getIntent().getStringExtra("localTitle"));
        text.setText(getIntent().getStringExtra("localCaption"));
        content.addView(title);
        content.addView(text);
        content.addView(button("保存云端草稿", this::saveDraft));
        restoreDraft();
        if (!chosen.isEmpty() && uploaded.size() == chosen.size()) {
            inventory.setText("已自动选好 " + uploaded.size() + " 项。图文平台用照片，YouTube 用视频。");
        } else inventory.setText("已自动选好 " + chosen.size() + " 项。");

        content.addView(label("发布到", 19));
        target = spinner(NAMES);
        visibility = spinner(new String[]{"YouTube：私密", "YouTube：不公开列出", "YouTube：公开"});
        audience = spinner(new String[]{"YouTube：请选择受众", "非面向儿童", "面向儿童"});
        content.addView(target);
        content.addView(visibility);
        content.addView(audience);
        target.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View row, int position, long id) {
                int visible = position == 2 ? android.view.View.VISIBLE : android.view.View.GONE;
                visibility.setVisibility(visible);
                audience.setVisibility(visible);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        visibility.setVisibility(android.view.View.GONE);
        audience.setVisibility(android.view.View.GONE);
        content.addView(StoryUi.button(this, "上传并自动发布", true, this::confirmAutoPublish));
        content.addView(button("查看自动发布进度", this::checkAutoPublish));
        content.addView(button("预览并确认发布", this::reviewPublish));
        content.addView(button("查看最近发布结果", this::publishStatus));
    }

    private void renderSettings(LinearLayout content) {
        try {
            content.addView(label("当前版本 " + AppUpdate.installed(this, 0).versionName, 14));
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        content.addView(button("检查并下载最新版", this::checkUpdate));
        content.addView(label("自动准备草稿", 19));
        android.widget.Switch sync = new android.widget.Switch(this);
        sync.setText("在 Wi‑Fi 下自动同步选中的素材");
        sync.setChecked(StorySettings.get(this).getBoolean("autoCloud", false));
        content.addView(sync);
        android.widget.Switch vision = new android.widget.Switch(this);
        vision.setText("允许百炼自动识别并写文案");
        vision.setChecked(StorySettings.get(this).getBoolean("autoVision", false));
        content.addView(vision);
        android.widget.Switch places = new android.widget.Switch(this);
        places.setText("联网查找附近景点");
        places.setChecked(StorySettings.get(this).getBoolean("nearbyPlaces", false));
        content.addView(places);
        places.setOnClickListener(view -> {
            if (!places.isChecked()) {
                StorySettings.get(this).edit().putBoolean("nearbyPlaces", false).apply();
                getSharedPreferences("nearby-places", MODE_PRIVATE).edit().clear().apply();
                return;
            }
            if (!connected()) { places.setChecked(false); return; }
            new AlertDialog.Builder(this).setTitle("识别附近景点")
                .setMessage("开启后，工作台会把约百米精度的拍摄位置通过素材库发给高德地图，查询附近景点。")
                .setNegativeButton("取消", (d,w) -> places.setChecked(false))
                .setOnCancelListener(d -> places.setChecked(false))
                .setPositiveButton("允许", (d,w) -> {
                    StorySettings.get(this).edit().putBoolean("nearbyPlaces", true).apply();
                    perform("正在检查景点查询…", () -> api.get("/health"), value ->
                        status.setText(value.optBoolean("placesConfigured") ? "已开启联网景点查询。" :
                            "素材库尚未接入高德，目前使用离线地标。"));
                }).show();
        });
        sync.setOnClickListener(view -> {
            if (sync.isChecked() && !connected()) { sync.setChecked(false); return; }
            StorySettings.get(this).edit().putBoolean("autoCloud", sync.isChecked()).apply();
            AlbumJob.followSettings(this);
            status.setText(sync.isChecked() ? "自动整理已开启。发布仍需审批。" : "已暂停自动上传。");
        });
        vision.setOnClickListener(view -> {
            if (!vision.isChecked()) {
                StorySettings.get(this).edit().putBoolean("autoVision", false).apply();
                return;
            }
            new AlertDialog.Builder(this).setTitle("允许自动识别")
                .setMessage("工作台会把自动选中的照片副本交给百炼识别；有拍摄定位时，约略坐标可交给系统地理编码服务识别城市。")
                .setNegativeButton("取消", (d,w) -> vision.setChecked(false))
                .setOnCancelListener(d -> vision.setChecked(false))
                .setPositiveButton("允许", (d,w) -> StorySettings.get(this).edit().putBoolean("autoVision", true).apply()).show();
        });
        content.addView(label("平台账号", 19));
        accounts = label("连接素材库后查看授权状态。", 14);
        content.addView(accounts);
        for (int index = 0; index < IDS.length; index++) {
            int i = index;
            content.addView(button("授权 " + NAMES[i], () -> authorize(i)));
        }
        content.addView(button("刷新账号状态", this::refreshAccounts));
        target = spinner(NAMES);
        content.addView(target);
        content.addView(button("断开所选平台", this::askDisconnect));
    }

    private void checkUpdate() {
        if (api == null) {
            new AlertDialog.Builder(this).setTitle("还未连接华为云")
                .setMessage("相册日记从华为云获取新版。首次连接后，检查更新和上传合集都会使用这条连接。")
                .setNegativeButton("取消", null).setPositiveButton("连接华为云", (d,w) -> {
                    connection.setVisibility(android.view.View.VISIBLE);
                    if (DefaultCloud.ADDRESS.isEmpty()) address.requestFocus();
                    else secret.requestFocus();
                }).show();
            return;
        }
        StoryApi source = api;
        performUpdate("正在向华为云检查更新…", () -> source.get("/updates/latest"), value -> {
            AppUpdate.Release release = AppUpdate.Release.read(value);
            if (release.code() <= AppUpdate.version(AppUpdate.installed(this, 0))) {
                status.setText("已是最新版本。");
                new AlertDialog.Builder(this).setMessage("当前已是最新版本。").setPositiveButton("好", null).show();
                return;
            }
            status.setText("发现新版本 " + release.name() + "。");
            downloadUpdate(release);
        });
    }
    private void performUpdate(String progress, Call operation, Result done) {
        if (updating) return;
        updating = true;
        AlertDialog dialog = new AlertDialog.Builder(this).setMessage(progress).setCancelable(false).show();
        updateTasks.execute(() -> {
            try {
                JSONObject result = operation.run();
                runOnUiThread(() -> {
                    dialog.dismiss();
                    if (isDestroyed()) return;
                    updating = false;
                    try { done.accept(result); }
                    catch (Exception failure) { showUpdateError(failure); }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    dialog.dismiss();
                    if (isDestroyed()) return;
                    updating = false;
                    showUpdateError(failure);
                });
            }
        });
    }
    private void showUpdateError(Exception failure) {
        String message = failure.getMessage();
        if (message == null || !message.matches("(?s).*[\u4e00-\u9fff].*"))
            message = "无法访问华为云。请检查网络和已连接的 HTTPS 地址。";
        new AlertDialog.Builder(this).setTitle("暂时无法更新").setMessage(message).setPositiveButton("好", null).show();
    }

    private void requestInstall(AppUpdate.Release release) {
        if (getPackageManager().canRequestPackageInstalls()) {
            AppUpdate.install(this);
            return;
        }
        new AlertDialog.Builder(this).setTitle("允许安装更新")
            .setMessage("新版已下载。请允许「相册日记」安装应用，返回后确认安装。")
            .setNegativeButton("取消", null)
            .setPositiveButton("打开设置", (d, w) -> {
                pendingUpdate = release;
                try {
                    startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())), INSTALL_PERMISSION);
                } catch (android.content.ActivityNotFoundException unavailable) {
                    pendingUpdate = null;
                    status.setText("此设备限制了应用内安装。");
                }
            }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != INSTALL_PERMISSION || pendingUpdate == null) return;
        AppUpdate.Release release = pendingUpdate;
        pendingUpdate = null;
        if (!getPackageManager().canRequestPackageInstalls()) { status.setText("安装已取消。"); return; }
        if (!AppUpdate.file(this).isFile()) { downloadUpdate(release); return; }
        try { AppUpdate.install(this); }
        catch (Exception failure) { showUpdateError(failure); }
    }

    private void downloadUpdate(AppUpdate.Release release) {
        StoryApi source = api;
        performUpdate("正在从华为云下载安装包…", () -> {
            AppUpdate.download(getApplicationContext(), source, release);
            return new JSONObject();
        }, ignored -> {
            status.setText("新版已下载，请确认安装。");
            requestInstall(release);
        });
    }

    private void restoreDraft() {
        String raw = getIntent().getStringExtra("eventState");
        if (raw != null) try {
            JSONObject state = new JSONObject(raw);
            JSONObject records = state.optJSONObject("uploaded");
            if (records != null) for (Uri uri : chosen) {
                JSONObject item = records.optJSONObject(uri.toString());
                if (item != null) uploaded.put(uri, item);
            }
            if (state.has("draftId") && !uploaded.isEmpty()) {
                lastDraft = state.getString("draftId");
                JSONObject data = draftData(-1);
                if (data != null) draftSignature = data.toString();
            }
        } catch (Exception ignored) { }
        if (eventId != null) {
            String job = StorySettings.get(this).getString(jobKey(), "");
            String[] values = job.split(":", 2);
            if (values.length == 2) {
                lastPlatform = values[0];
                lastDraft = values[1];
                draftSignature = null;
            }
        }
    }

    private String jobKey() { return "last-job:" + StorySettings.get(this).getString("address", "") + ":" + eventId; }
    private void addThumbnails(LinearLayout content) {
        if (android.os.Build.VERSION.SDK_INT < 29 || chosen.isEmpty()) return;
        LinearLayout row = new LinearLayout(this);
        content.addView(row);
        for (Uri uri : chosen) {
            android.widget.ImageView image = new android.widget.ImageView(this);
            image.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            image.setBackground(StoryUi.background(this, StoryUi.SURFACE, 9));
            image.setClipToOutline(true);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(76), 1f);
            params.rightMargin = dp(4);
            row.addView(image, params);
            tasks.submit(() -> {
                try {
                    android.graphics.Bitmap bitmap = getContentResolver().loadThumbnail(uri, new android.util.Size(200,200), null);
                    runOnUiThread(() -> { if (!isDestroyed()) image.setImageBitmap(bitmap); });
                } catch (Exception ignored) { }
            });
        }
    }

    private interface Call { JSONObject run() throws Exception; }
    private interface Result { void accept(JSONObject value) throws Exception; }

    private void perform(String progress, Call operation, Result done) {
        if (busy) { status.setText("正在处理，请稍等。"); return; }
        busy = true;
        status.setText(progress);
        tasks.execute(() -> {
            try {
                JSONObject result = operation.run();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    try { done.accept(result); }
                    catch (Exception failure) { status.setText("操作未完成。"); }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    String message = failure.getMessage();
                    status.setText(message == null || !message.matches("(?s).*[\u4e00-\u9fff].*") ?
                        "连接或操作失败，请检查地址、密钥和网络。" : message);
                });
            }
        });
    }

    private boolean connected() {
        if (api != null) return true;
        status.setText("请先连接素材库。");
        return false;
    }
    private void connect(LinearLayout connection) {
        if (busy) return;
        try {
            String selectedAddress = address.getText().toString().trim();
            String enteredToken = secret.getText().toString();
            StoryApi candidate = new StoryApi(selectedAddress, enteredToken);
            perform("正在连接素材库…", () -> candidate.get("/oauth/status"), result -> {
                boolean same = selectedAddress.equals(StorySettings.get(this).getString("address", ""));
                StorySettings.connect(this, selectedAddress, enteredToken);
                api = candidate;
                secret.setText("");
                connection.setVisibility(android.view.View.GONE);
                if (!same) {
                    uploaded.clear(); lastDraft = null; draftSignature = null; lastPlatform = null;
                    if (inventory != null) inventory.setText("本次选中 " + chosen.size() + " 项。");
                }
                showAccounts(result);
                status.setText("素材库连接成功。");
            });
        } catch (IllegalArgumentException error) { status.setText(error.getMessage()); }
    }
    private void showAccounts(JSONObject result) {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < IDS.length; i++) {
            JSONObject platform = result.optJSONObject(IDS[i]);
            if (i > 0) lines.append('\n');
            lines.append(NAMES[i]).append("  ");
            if (platform == null || !platform.optBoolean("configured")) lines.append("后台待配置");
            else lines.append(platform.optBoolean("connected") ? "已授权" : "待授权");
        }
        accounts.setText(lines.toString());
    }
    private void refreshAccounts() {
        if (!connected()) return;
        perform("正在读取账号状态…", () -> api.get("/oauth/status"), result -> {
            showAccounts(result);
            status.setText("账号状态已更新。");
        });
    }
    private void authorize(int index) {
        if (!connected()) return;
        perform("正在获取平台授权页面…", () -> api.post("/oauth/" + IDS[index] + "/start", new JSONObject()), result -> {
            Uri uri = Uri.parse(result.getString("url"));
            if (!isPlatformAuthorizationUri(IDS[index], uri)) {
                status.setText("平台授权地址无效。");
                return;
            }
            status.setText("请在系统浏览器授权，再返回相册日记。");
            returningFromLogin = true;
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        });
    }
    private static boolean isPlatformAuthorizationUri(String platform, Uri uri) {
        if (!"https".equals(uri.getScheme())) return false;
        String authority = uri.getEncodedAuthority();
        return switch (platform) {
            case "instagram" -> "www.instagram.com".equals(authority)
                    || ("www.facebook.com".equals(authority) && "/dialog/oauth".equals(uri.getEncodedPath()));
            case "x" -> "x.com".equals(authority);
            case "youtube" -> "accounts.google.com".equals(authority);
            default -> false;
        };
    }
    @Override protected void onResume() {
        super.onResume();
        if (api == null) api = StorySettings.api(this);
        if (returningFromLogin) { returningFromLogin = false; refreshAccounts(); }
        if (!settingsPage && eventId != null && !openingUploadStarted && !chosen.isEmpty() && api != null) {
            openingUploadStarted = true;
            if (uploaded.size() < chosen.size()) upload();
            else status.setText("本组素材已同步到华为云。");
        }
    }
    private void openSettings() { startActivity(new Intent(this, CloudActivity.class).putExtra("settings", true)); }
    private void askUpload() {
        if (!connected()) return;
        if (chosen.isEmpty()) { status.setText("请返回首页，先选择照片或视频。"); return; }
        new AlertDialog.Builder(this).setTitle("上传本次选中的素材")
            .setMessage("原件将存入已连接的私有素材库。本操作会上传所选照片和视频。")
            .setNegativeButton("返回", null).setPositiveButton("开始上传", (dialog, button) -> upload()).show();
    }
    private void upload() {
        perform("正在上传素材…", () -> {
            int failed = 0;
            String reason = "";
            for (Uri uri : chosen) {
                if (uploaded.containsKey(uri)) continue;
                if (Thread.currentThread().isInterrupted()) break;
                try { uploaded.put(uri, AutoAlbum.uploadOnce(getApplicationContext(), api, eventId, uri)); }
                catch (StoryApi.HttpFailure error) { failed++; reason = error.getMessage(); }
                catch (Exception error) { failed++; reason = "请检查手机网络和华为云连接。"; break; }
            }
            return new JSONObject().put("size", uploaded.size()).put("failed", failed).put("reason", reason);
        }, result -> {
            inventory.setText("已上传 " + result.getInt("size") + " / " + chosen.size() + " 项。");
            status.setText(result.getInt("failed") == 0 ? "本组素材已同步到华为云。" :
                "同步未完成。" + result.optString("reason") + "可点「上传本次素材」重试。");
        });
    }
    private String autoJobKey(int platform) {
        return jobKey() + ":auto:" + IDS[platform];
    }

    private void confirmAutoPublish() {
        if (!connected() || busy) return;
        if (eventId == null || chosen.isEmpty()) { status.setText("请先从首页打开相册分组。"); return; }
        int platform = target.getSelectedItemPosition();
        int scope = visibility.getSelectedItemPosition();
        int viewers = audience.getSelectedItemPosition();
        if (platform == 2 && viewers == 0) { status.setText("请先选择 YouTube 的受众。"); return; }
        String details = platform == 2 ? "\n" + visibility.getSelectedItem() + " · " + audience.getSelectedItem() : "";
        new AlertDialog.Builder(this).setTitle("上传并自动发布到 " + NAMES[platform])
            .setMessage("所选素材会上传到华为云。GPT 会读取去除拍摄元数据的照片副本，并生成文案。成功后会直接发布到该账号。" + details)
            .setNegativeButton("取消", null)
            .setPositiveButton("授权并开始", (d, w) -> perform("正在上传并提交自动发布…",
                () -> submitAutoPublish(platform, scope, viewers), this::showAutoStatus)).show();
    }

    private JSONObject submitAutoPublish(int platform, int scope, int viewers) throws Exception {
        var settings = StorySettings.get(this);
        String preference = autoJobKey(platform);
        String job = settings.getString(preference, "");
        if (!job.isEmpty()) {
            JSONObject existing;
            try { existing = api.get("/auto-publish/" + job); }
            catch (StoryApi.HttpFailure error) {
                if (error.status != 404) throw error;
                existing = null;
            }
            if (existing != null) {
                if (!"failed".equals(existing.optString("status"))) return existing;
                job = "";
            }
        }
        if (!api.get("/auto-publish").optBoolean("gptConfigured")) throw new java.io.IOException("素材库尚未配置 GPT。");
        for (Uri uri : chosen) {
            if (!uploaded.containsKey(uri))
                uploaded.put(uri, AutoAlbum.uploadOnce(getApplicationContext(), api, eventId, uri));
        }
        JSONArray media = new JSONArray();
        for (Uri uri : chosen) media.put(uploaded.get(uri).getString("id"));
        if (job.isEmpty()) job = java.util.UUID.randomUUID().toString();
        if (!settings.edit().putString(preference, job).commit()) throw new java.io.IOException("无法保存发布任务编号。");
        JSONObject input = new JSONObject().put("id", job).put("mediaIds", media).put("platform", IDS[platform])
            .put("confirm", true);
        if (platform == 2) input.put("privacy", PRIVACY[scope]).put("madeForKids", viewers == 2);
        return api.post("/auto-publish", input);
    }

    private void checkAutoPublish() {
        if (!connected() || busy) return;
        String job = StorySettings.get(this).getString(autoJobKey(target.getSelectedItemPosition()), "");
        if (job.isEmpty()) { status.setText("这个平台还没有自动发布任务。"); return; }
        perform("正在查询自动发布…", () -> api.get("/auto-publish/" + job), this::showAutoStatus);
    }

    private void showAutoStatus(JSONObject result) {
        String current = result.optString("status");
        status.setText(switch (current) {
            case "published" -> "已发布，平台编号：" + result.optString("publishedId");
            case "needs_check" -> "发布结果待确认。请到平台核对。";
            case "failed" -> result.optString("error", "自动发布任务失败。");
            case "running" -> "文案已生成，正在发布。";
            default -> "任务已提交，可稍后查看自动发布进度。";
        });
        status.requestFocus();
    }
    private void askVision() {
        if (!connected() || busy) return;
        JSONArray photos = new JSONArray();
        for (JSONObject item : uploaded.values()) {
            if (photos.length() == 4) break;
            if ("photo".equals(item.optString("kind"))) photos.put(item.optString("id"));
        }
        if (photos.length() == 0) { status.setText("请先上传照片。"); return; }
        new AlertDialog.Builder(this).setTitle("识别 " + photos.length() + " 张照片")
            .setMessage("将照片的发布副本交给百炼识别。生成的文案会放入编辑框，由你核对。")
            .setNegativeButton("取消", null).setPositiveButton("开始识别", (dialog, button) -> {
                perform("正在识别画面…", () -> api.post("/vision", new JSONObject().put("allowProvider", true)
                    .put("mediaIds", photos)), result -> {
                        if (title.getText().length() == 0) title.setText("周末随手拍");
                        text.setText(result.getString("caption"));
                        status.setText("已生成文案草稿，请核对细节。");
                    });
            }).show();
    }
    private JSONObject draftData(int platform) {
        if (uploaded.isEmpty() || title.getText().toString().trim().isEmpty() ||
            text.getText().toString().trim().isEmpty()) {
            status.setText("请先上传素材，并填好标题和文案。");
            return null;
        }
        JSONArray ids = new JSONArray();
        for (JSONObject item : uploaded.values()) {
            boolean video = "video".equals(item.optString("kind"));
            if ((platform == 2 && !video) || ((platform == 0 || platform == 1) && video)) continue;
            ids.put(item.optString("id"));
        }
        if (ids.length() == 0) {
            status.setText(platform == 2 ? "本组素材没有已上传的视频。" : "本组素材没有已上传的照片。");
            return null;
        }
        String caption = text.getText().toString().trim();
        if (platform == 1 && caption.codePointCount(0, caption.length()) > 125) {
            caption = caption.substring(0, caption.offsetByCodePoints(0, 124)).trim() + "…";
        }
        try { return new JSONObject().put("title", title.getText().toString().trim())
            .put("text", caption).put("mediaIds", ids); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private String saveIfChanged(JSONObject payload) throws Exception {
        String signature = payload.toString();
        if (lastDraft != null && signature.equals(draftSignature)) return lastDraft;
        lastDraft = null;
        lastPlatform = null;
        String id = api.post("/drafts", payload).getString("id");
        lastDraft = id;
        draftSignature = signature;
        return id;
    }
    private void saveDraft() {
        if (!connected() || busy) return;
        JSONObject payload = draftData(-1);
        if (payload == null) return;
        perform("正在保存草稿…", () -> new JSONObject().put("id", saveIfChanged(payload)),
            result -> status.setText("草稿已保存在素材库。"));
    }
    private void reviewPublish() {
        if (!connected() || busy) return;
        int index = target.getSelectedItemPosition();
        int visibleIndex = visibility.getSelectedItemPosition();
        int audienceIndex = audience.getSelectedItemPosition();
        if (index == 2 && audienceIndex == 0) { status.setText("请先选择 YouTube 的受众。"); return; }
        JSONObject payload = draftData(index);
        if (payload == null) return;
        String preview = payload.optString("title") + "\n\n" + payload.optString("text") +
            "\n\n发布素材：" + payload.optJSONArray("mediaIds").length() + (index == 2 ? " 段视频\n" + visibility.getSelectedItem() + " · " :
                " 张照片") + (index == 2 ?
                audience.getSelectedItem() : "\n发布到账号主页");
        new AlertDialog.Builder(this).setTitle("确认发布到 " + NAMES[index])
            .setMessage(preview).setNegativeButton("返回编辑", null)
            .setPositiveButton("确认发布", (dialog, button) -> perform("正在提交发布任务…", () -> {
                String id = saveIfChanged(payload);
                lastPlatform = IDS[index];
                JSONObject input = new JSONObject().put("draftId", id).put("confirm", true);
                if (index == 2) input.put("privacy", PRIVACY[visibleIndex]).put("madeForKids", audienceIndex == 2);
                JSONObject result = api.post("/publish/" + IDS[index], input);
                if (eventId != null) StorySettings.get(this).edit().putString(jobKey(), lastPlatform + ":" + id).apply();
                return result;
            }, result -> status.setText("任务已提交，点「查看最近发布结果」查看进度。"))).show();
    }
    private void publishStatus() {
        if (!connected() || busy) return;
        if (lastDraft == null || lastPlatform == null) { status.setText("本次还没有发布任务。"); return; }
        perform("正在查询发布进度…", () -> api.get("/publish/" + lastPlatform + "/" + lastDraft), result -> {
            String state = result.optString("status");
            status.setText(state.equals("published") ? "平台已返回发布 ID：" + result.optString("id")
                : state.equals("running") ? "平台正在处理，请稍后再查。"
                : "结果需要核对。请先在平台检查内容是否已出现。");
        });
    }
    private void askDisconnect() {
        if (!connected()) return;
        int index = target.getSelectedItemPosition();
        new AlertDialog.Builder(this).setTitle("断开 " + NAMES[index])
            .setMessage("将从服务器删除这个平台的已保存登录令牌。")
            .setNegativeButton("取消", null).setPositiveButton("断开", (dialog, button) -> {
                perform("正在断开…", () -> {
                    api.post("/oauth/" + IDS[index] + "/disconnect", new JSONObject());
                    return api.get("/oauth/status");
                }, result -> { showAccounts(result); status.setText("此平台账号已断开。"); });
            }).show();
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String value, int size) {
        TextView view = StoryUi.text(this, value, size, size >= 19 ? StoryUi.INK : StoryUi.FADE, size >= 19);
        view.setPadding(0, dp(10), 0, dp(6));
        return view;
    }
    private EditText field(String hint, boolean multiple) {
        EditText view = new EditText(this);
        view.setHint(hint);
        view.setSingleLine(!multiple);
        view.setTextColor(StoryUi.INK);
        view.setHintTextColor(StoryUi.FADE);
        view.setBackground(StoryUi.outlined(this, StoryUi.WHITE, StoryUi.BORDER, 9));
        view.setPadding(dp(13), dp(12), dp(13), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        view.setLayoutParams(params);
        if (multiple) {
            view.setMinLines(4);
            view.setGravity(android.view.Gravity.TOP);
        }
        return view;
    }
    private Spinner spinner(String[] values) {
        Spinner view = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        view.setAdapter(adapter);
        view.setPadding(dp(8), dp(6), dp(8), dp(6));
        return view;
    }
    private Button button(String title, Runnable action) {
        return StoryUi.button(this, title, false, action);
    }
    @Override protected void onDestroy() {
        updateTasks.shutdownNow();
        tasks.shutdownNow();
        super.onDestroy();
    }
}
