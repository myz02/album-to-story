package com.albumtostory.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AlbumReader {
    record Item(Uri uri, String name, LocalDate date, Double latitude, Double longitude, boolean video) {
        boolean hasLocation() { return latitude != null && longitude != null; }
    }
    private static final DateTimeFormatter EXIF_DATE = DateTimeFormatter.ofPattern("uuuu:MM:dd", Locale.ROOT);
    private static final DateTimeFormatter VIDEO_DATE = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT);
    private static final Pattern VIDEO_LOCATION = Pattern.compile("^([+-][0-9]+(?:\\.[0-9]+)?)([+-][0-9]+(?:\\.[0-9]+)?).*");
    private final android.content.Context context;
    private final ContentResolver resolver;

    AlbumReader(android.content.Context context) {
        this.context = context;
        this.resolver = context.getContentResolver();
    }

    Item read(Uri uri) {
        String type = resolver.getType(uri);
        boolean video = type != null && type.startsWith("video/");
        String name = video ? "视频" : "照片";
        LocalDate day = null;
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int timeColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN);
                if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = cursor.getString(nameColumn);
                if (timeColumn >= 0 && cursor.getLong(timeColumn) > 0) {
                    day = Instant.ofEpochMilli(cursor.getLong(timeColumn)).atZone(ZoneId.systemDefault()).toLocalDate();
                }
            }
        } catch (RuntimeException ignored) {
            // Some picker providers expose media bytes but no queryable columns.
        }
        Double latitude = null;
        Double longitude = null;
        if (video) {
            MediaMetadataRetriever meta = new MediaMetadataRetriever();
            try {
                meta.setDataSource(context, uri);
                String location = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
                Matcher matcher = VIDEO_LOCATION.matcher(location == null ? "" : location);
                if (matcher.matches()) {
                    latitude = Double.parseDouble(matcher.group(1));
                    longitude = Double.parseDouble(matcher.group(2));
                }
                if (day == null) day = datePrefix(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), 8, VIDEO_DATE);
            } catch (Exception ignored) {
                // A detail may be unavailable even when the selected item can be opened.
            } finally {
                try { meta.release(); } catch (Exception ignored) { }
            }
        } else {
            try (InputStream stream = resolver.openInputStream(uri)) {
                if (stream != null) {
                    ExifInterface exif = new ExifInterface(stream);
                    float[] coordinates = new float[2];
                    if (exif.getLatLong(coordinates)) {
                        latitude = (double) coordinates[0];
                        longitude = (double) coordinates[1];
                    }
                    if (day == null) day = datePrefix(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), 10, EXIF_DATE);
                }
            } catch (Exception ignored) {
                // Screenshots and some formats do not contain readable EXIF.
            }
        }
        if (latitude != null && (Math.abs(latitude) > 90 || longitude == null || Math.abs(longitude) > 180)) {
            latitude = null;
            longitude = null;
        }
        return new Item(uri, name, day, latitude, longitude, video);
    }

    private static LocalDate datePrefix(String value, int length, DateTimeFormatter format) {
        if (value == null || value.length() < length) return null;
        try { return LocalDate.parse(value.substring(0, length), format); }
        catch (RuntimeException ignored) { return null; }
    }
}
