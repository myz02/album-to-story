package com.albumtostory.android;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

final class NearbyPlaces {
    private final StoryApi api;
    private final SharedPreferences cache;
    private boolean unavailable;
    NearbyPlaces(Context context) {
        api = StorySettings.get(context).getBoolean("nearbyPlaces", false) ? StorySettings.api(context) : null;
        cache = context.getSharedPreferences("nearby-places", Context.MODE_PRIVATE);
    }

    String find(Outings.Point point) {
        if (api == null || Thread.currentThread().isInterrupted()) return "";
        long north = Math.round(point.lat() * 1000), east = Math.round(point.lon() * 1000);
        String key = north + ":" + east;
        long now = System.currentTimeMillis();
        long expires = cache.getLong(key + ":expires", 0);
        if (expires > now) return cache.getString(key, "");
        if (unavailable) return "";
        try {
            JSONObject result = api.post("/places/nearby",
                new JSONObject().put("latitude", north / 1000.0).put("longitude", east / 1000.0));
            String name = result.optString("attraction", "");
            cache.edit().putString(key, name).putLong(key + ":expires", now + (name.isEmpty() ? 1 : 14) * 86_400_000L).apply();
            return name;
        } catch (Exception ignored) {
            unavailable = true;
            return "";
        }
    }
}
