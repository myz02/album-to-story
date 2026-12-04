package com.albumtostory.android;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.location.Address;
import android.location.Geocoder;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

final class AutoAlbum {
    private static final long DAY = 86_400_000L;
    private static final AtomicBoolean running = new AtomicBoolean();
    private static final String[] IMAGE_TYPES = {"image/jpeg","image/png","image/webp"};
    record Asset(Uri uri, long time, int width, int height, boolean video, Double lat, Double lon) {
        long pixels() { return (long) width * height; }
    }
    record Event(String id, LocalDate date, Outings.Point point, int total, List<Asset> picks, String attraction) { }

    static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT < 33) return allowed(c, Manifest.permission.READ_EXTERNAL_STORAGE);
        return allowed(c, Manifest.permission.READ_MEDIA_IMAGES) || allowed(c, Manifest.permission.READ_MEDIA_VIDEO) ||
            (Build.VERSION.SDK_INT >= 34 && allowed(c, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED));
    }
    static boolean allowed(Context c, String name) {
        return c.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED;
    }
    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 34) return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.ACCESS_MEDIA_LOCATION};
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION};
        if (Build.VERSION.SDK_INT >= 29) return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    static List<Event> scan(Context context) {
        if (!hasAccess(context)) return Collections.emptyList();
        List<Asset> all = new ArrayList<>();
        collect(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, all);
        collect(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, all);
        List<Outings.Shot<Asset>> shots = new ArrayList<>();
        for (Asset item : all) {
            LocalDate day = Instant.ofEpochMilli(item.time).atZone(ZoneId.systemDefault()).toLocalDate();
            Outings.Point point = item.lat == null || item.lon == null ? null : new Outings.Point(item.lat, item.lon);
            shots.add(new Outings.Shot<>(item, day, item.time, item.video, point));
        }
        List<Event> events = new ArrayList<>();
        NearbyPlaces places = new NearbyPlaces(context);
        for (Outings.Visit<Asset> visit : Outings.find(shots, LocalDate.now(), places::find)) {
            List<Asset> cluster = new ArrayList<>();
            for (Outings.Shot<Asset> shot : visit.shots()) cluster.add(shot.item());
            String id = "visit." + visit.date() + "." + cluster.get(0).uri().getLastPathSegment() + "." + cluster.get(0).video();
            events.add(new Event(id, visit.date(), visit.point(), cluster.size(), picks(cluster), visit.attraction()));
        }
        return events;
    }

    private static void collect(Context c, Uri base, boolean video, List<Asset> out) {
        List<String> fields = new ArrayList<>(java.util.Arrays.asList("_id", "datetaken", "mime_type", "width", "height", "_display_name"));
        if (Build.VERSION.SDK_INT >= 29) fields.add("relative_path");
        long cutoff = System.currentTimeMillis() - 28 * DAY;
        AlbumReader reader = new AlbumReader(c);
        int read = 0;
        try (Cursor cursor = c.getContentResolver().query(base, fields.toArray(new String[0]),
                "datetaken >= ?", new String[]{String.valueOf(cutoff)}, "datetaken DESC")) {
            while (cursor != null && cursor.moveToNext() && read++ < (video ? 70 : 200) && !Thread.currentThread().isInterrupted()) {
                long time = cursor.getLong(1);
                if (time > System.currentTimeMillis() + 60_000) continue;
                String mime = cursor.getString(2);
                if (video ? !"video/mp4".equals(mime) : !java.util.Arrays.asList(IMAGE_TYPES).contains(mime)) continue;
                String name = String.valueOf(cursor.getString(5)).toLowerCase(Locale.ROOT);
                String folder = fields.size() > 6 ? String.valueOf(cursor.getString(6)).toLowerCase(Locale.ROOT) : "";
                if (name.contains("screenshot") || folder.contains("screenshots") || folder.contains("download") ||
                    (Build.VERSION.SDK_INT >= 29 && !folder.startsWith("dcim/"))) continue;
                Uri uri = ContentUris.withAppendedId(base, cursor.getLong(0));
                Double lat = null, lon = null;
                if (Build.VERSION.SDK_INT < 29 || allowed(c, Manifest.permission.ACCESS_MEDIA_LOCATION)) {
                    try {
                        Uri source = Build.VERSION.SDK_INT >= 29 ? MediaStore.setRequireOriginal(uri) : uri;
                        AlbumReader.Item details = reader.read(source);
                        lat = details.latitude(); lon = details.longitude();
                    } catch (RuntimeException ignored) {
                        if (video) {
                            AlbumReader.Item details = reader.read(uri);
                            lat = details.latitude(); lon = details.longitude();
                        }
                    }
                }
                out.add(new Asset(uri, time, cursor.getInt(3), cursor.getInt(4), video, lat, lon));
            }
        } catch (RuntimeException ignored) { }
    }

    private static List<Asset> picks(List<Asset> cluster) {
        List<Asset> ranked = new ArrayList<>(cluster);
        ranked.sort(Comparator.comparingLong(Asset::pixels).reversed().thenComparingLong(Asset::time));
        List<Asset> picked = new ArrayList<>();
        Asset video = null;
        for (Asset candidate : ranked) {
            if (candidate.video) { if (video == null) video = candidate; continue; }
            if (picked.stream().anyMatch(other -> Math.abs(other.time - candidate.time) < 45_000)) continue;
            if (picked.size() < 4) picked.add(candidate);
        }
        picked.sort(Comparator.comparingLong(Asset::time));
        if (video != null) picked.add(video);
        return picked;
    }

    private static SharedPreferences drafts(Context context) { return context.getSharedPreferences("story-drafts", Context.MODE_PRIVATE); }
    private static String key(Context context, String eventId) {
        return StorySettings.get(context).getString("address", "") + "|" + eventId;
    }
    static JSONObject saved(Context context, Event event) {
        return saved(context, key(context, event.id));
    }
    private static JSONObject saved(Context context, String key) {
        try { return new JSONObject(drafts(context).getString(key, "{}")); }
        catch (Exception bad) { return new JSONObject(); }
    }
    static synchronized JSONObject uploadOnce(Context context, StoryApi api, String eventId, Uri uri) throws Exception {
        if (eventId == null) return api.upload(context, uri);
        String key = key(context, eventId);
        JSONObject state = saved(context, key);
        JSONObject uploads = state.optJSONObject("uploaded");
        if (uploads == null) { uploads = new JSONObject(); state.put("uploaded", uploads); }
        String source = uri.toString();
        JSONObject entry = uploads.optJSONObject(source);
        if (entry != null) return entry;
        entry = api.upload(context, uri);
        uploads.put(source, entry);
        drafts(context).edit().putString(key, state.toString()).apply();
        return entry;
    }
    private static synchronized void saveDraft(Context context, String eventId, JSONObject fields) throws Exception {
        String key = key(context, eventId);
        JSONObject state = saved(context, key);
        java.util.Iterator<String> names = fields.keys();
        while (names.hasNext()) {
            String name = names.next();
            if (!"uploaded".equals(name)) state.put(name, fields.get(name));
        }
        drafts(context).edit().putString(key, state.toString()).apply();
    }
    private static String city(Context c, Event e) {
        if (!Geocoder.isPresent() || e.point == null) return "";
        try {
            List<Address> matches = new Geocoder(c, Locale.SIMPLIFIED_CHINESE)
                .getFromLocation(Math.round(e.point.lat() * 10) / 10.0, Math.round(e.point.lon() * 10) / 10.0, 1);
            if (matches == null || matches.isEmpty()) return "";
            String city = matches.get(0).getLocality();
            return city == null ? "" : city;
        } catch (Exception ignored) { return ""; }
    }

    static void prepare(Context c, List<Event> events) {
        if (!StorySettings.get(c).getBoolean("autoCloud", false) || !running.compareAndSet(false, true)) return;
        try {
            StoryApi api = StorySettings.api(c);
            if (api == null) return;
            boolean vision = StorySettings.get(c).getBoolean("autoVision", false);
            boolean visionConfigured = vision && api.get("/health").optBoolean("visionConfigured");
            int count = 0;
            for (Event event : events) {
                if (Thread.currentThread().isInterrupted() || count >= 2 || !hasAccess(c) ||
                    !StorySettings.get(c).getBoolean("autoCloud", false)) break;
                JSONObject state = saved(c, event);
                if (state.has("draftId") && (!visionConfigured || state.optBoolean("recognized"))) continue;
                count++;
                try { prepareOne(c, api, event, state, visionConfigured); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        finally { running.set(false); }
    }

    private static void prepareOne(Context c, StoryApi api, Event event, JSONObject state, boolean vision) throws Exception {
        JSONArray photos = new JSONArray();
        JSONArray media = new JSONArray();
        for (Asset asset : event.picks) {
            if (Thread.currentThread().isInterrupted() || !StorySettings.get(c).getBoolean("autoCloud", false) || !hasAccess(c)) return;
            JSONObject entry = uploadOnce(c, api, event.id, asset.uri);
            String id = entry.getString("id");
            media.put(id);
            if (!asset.video && photos.length() < 4) photos.put(id);
        }
        boolean recognized = false;
        String location = vision ? city(c, event) : "";
        String title = !event.attraction.isEmpty() ? event.attraction + "附近随记" :
            location.isEmpty() ? "相册随记" : location + "随记";
        String caption = event.date + " · " + (location.isEmpty() ? "地点待确认" : location) + "\n\n从这次拍摄里挑了几张，留个纪念。";
        if (vision && photos.length() > 0 && StorySettings.get(c).getBoolean("autoVision", false)) {
            try {
                JSONObject result = api.post("/vision", new JSONObject().put("allowProvider", true).put("mediaIds", photos));
                caption = (location.isEmpty() ? "" : location + " · ") + result.getString("caption");
                recognized = true;
            } catch (Exception ignored) {
                // Save the metadata-based draft and retry recognition on a later scan.
            }
        }
        JSONObject saved = api.post("/drafts", new JSONObject().put("title", title).put("text", caption).put("mediaIds", media));
        state.put("draftId", saved.getString("id")).put("title", title).put("caption", caption)
            .put("recognized", recognized).put("city", location);
        saveDraft(c, event.id, state);
    }
}
