package com.albumtostory.android;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;

final class Outings {
    private static final long MINUTE = 60_000;
    record Point(double lat, double lon) {
        double distance(Point other) {
            double a = Math.sin(Math.toRadians(other.lat - lat) / 2);
            double b = Math.sin(Math.toRadians(other.lon - lon) / 2);
            double h = a * a + b * b * Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat));
            return 12_742_000 * Math.asin(Math.sqrt(Math.min(1, h)));
        }
    }
    record Shot<T>(T item, LocalDate date, long time, boolean video, Point point) { }
    record Visit<T>(LocalDate date, Point point, List<Shot<T>> shots, String attraction) { }
    private record Landmark(String name, Point point) { }
    // WGS84 centers from Wikidata Q2963705, Q2431174, Q1328025, Q973987, Q462372
    // and OpenStreetMap ways 40778038 and 241481796.
    private static final Landmark[] LANDMARKS = {
        new Landmark("中华恐龙园", new Point(31.826167, 119.997611)),
        new Landmark("天宁寺", new Point(31.776944, 119.965278)),
        new Landmark("东方明珠", new Point(31.24194, 121.49517)),
        new Landmark("豫园", new Point(31.229167, 121.4875)),
        new Landmark("上海迪士尼度假区", new Point(31.144, 121.657)),
        new Landmark("黄鹤楼", new Point(30.546944, 114.296944)),
        new Landmark("五四广场", new Point(36.06415, 120.37882)),
    };

    private static String landmark(Point point) {
        String name = "";
        double closest = 250;
        for (Landmark landmark : LANDMARKS) {
            double distance = point.distance(landmark.point);
            if (distance <= closest) { name = landmark.name; closest = distance; }
        }
        return name;
    }

    private static final class Group<T> {
        final Shot<T> start;
        final List<Shot<T>> shots = new ArrayList<>();
        Group(Shot<T> start) { this.start = start; }
        boolean accepts(Shot<T> shot) {
            Shot<T> last = shots.get(shots.size() - 1);
            if (!start.date.equals(shot.date) || shot.time - last.time > 90 * MINUTE) return false;
            if (start.point == null || shot.point == null) return start.point == shot.point;
            return start.point.distance(shot.point) <= 450;
        }
    }

    static <T> List<Visit<T>> find(List<Shot<T>> shots, LocalDate today, Function<Point,String> nearby) {
        List<Shot<T>> ordered = new ArrayList<>(shots);
        ordered.sort(Comparator.comparing(Shot<T>::time));
        List<Group<T>> groups = new ArrayList<>();
        for (Shot<T> shot : ordered) {
            Group<T> match = null;
            for (int i = groups.size() - 1; i >= 0; i--) {
                Group<T> group = groups.get(i);
                if (!group.start.date.equals(shot.date)) break;
                if (group.accepts(shot)) { match = group; break; }
            }
            if (match == null) { match = new Group<>(shot); groups.add(match); }
            match.shots.add(shot);
        }
        List<Visit<T>> visits = new ArrayList<>();
        int lookups = 0;
        for (int i = groups.size() - 1; i >= 0 && visits.size() < 10; i--) {
            Group<T> group = groups.get(i);
            Shot<T> start = group.start;
            if (start.date.isBefore(today.minusDays(13))) break;
            List<Shot<T>> photos = group.shots.stream().filter(shot -> !shot.video).collect(java.util.stream.Collectors.toList());
            if (photos.size() < 2) continue;
            long span = photos.get(photos.size() - 1).time - photos.get(0).time;
            int moments = 0;
            long prior = Long.MIN_VALUE / 2;
            for (Shot<T> photo : photos) if (photo.time - prior >= 45_000) {
                moments++;
                prior = photo.time;
            }
            if (moments < 2 || span < 2 * MINUTE) continue;
            if (start.point != null && routine(start, shots)) continue;
            String attraction = start.point == null ? "" : landmark(start.point);
            if (attraction.isEmpty() && start.point != null && lookups++ < 6) attraction = nearby.apply(start.point);
            boolean plausible = start.point == null ? moments >= 4 && span >= 12 * MINUTE :
                moments >= 3 && span >= 8 * MINUTE;
            if (!attraction.isEmpty() || plausible)
                visits.add(new Visit<>(start.date, start.point, group.shots, attraction));
        }
        return visits;
    }

    private static <T> boolean routine(Shot<T> start, List<Shot<T>> shots) {
        var dates = new HashSet<LocalDate>();
        LocalDate earliest = start.date;
        LocalDate latest = start.date;
        for (Shot<T> shot : shots) {
            if (shot.point == null || start.point.distance(shot.point) > 350) continue;
            dates.add(shot.date);
            if (shot.date.isBefore(earliest)) earliest = shot.date;
            if (shot.date.isAfter(latest)) latest = shot.date;
        }
        return dates.size() >= 3 && !latest.isBefore(earliest.plusDays(7));
    }
}
