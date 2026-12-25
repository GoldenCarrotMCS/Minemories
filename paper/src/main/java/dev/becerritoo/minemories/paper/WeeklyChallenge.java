package dev.becerritoo.minemories.paper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.WeekFields;
import java.util.List;
import java.util.Locale;

/** 每周摄影主题的纯规则模型，保证服务器重启和多端入口使用同一套判定。 */
record WeeklyChallenge(String id, String title, String description, int target, int reward, Kind kind) {
    enum Kind { FOREST, DRY, WATER, SNOW, RAIN, NIGHT }

    private static final List<WeeklyChallenge> ROTATION = List.of(
            new WeeklyChallenge("forest", "林间取景", "在森林、丛林或沼泽拍摄自然景色", 3, 3, Kind.FOREST),
            new WeeklyChallenge("drylands", "旷野与沙丘", "在沙漠、恶地或热带草原拍摄", 3, 3, Kind.DRY),
            new WeeklyChallenge("water", "水边记忆", "在海洋、河流、湖泊或海滩拍摄", 3, 3, Kind.WATER),
            new WeeklyChallenge("snow", "雪线之上", "在积雪、冰原或冻洋拍摄", 3, 3, Kind.SNOW),
            new WeeklyChallenge("rain", "雨中快门", "在降水或雷雨天气拍摄", 3, 3, Kind.RAIN),
            new WeeklyChallenge("night", "夜色留影", "在夜间拍摄一张照片", 3, 3, Kind.NIGHT)
    );

    static WeeklyChallenge current(Instant now) {
        LocalDate date = now.atZone(ZoneId.systemDefault()).toLocalDate();
        WeekFields fields = WeekFields.ISO;
        int year = date.get(fields.weekBasedYear());
        int week = date.get(fields.weekOfWeekBasedYear());
        int index = Math.floorMod(year * 53 + week - 1, ROTATION.size());
        return ROTATION.get(index);
    }

    static String weekKey(Instant now) {
        LocalDate date = now.atZone(ZoneId.systemDefault()).toLocalDate();
        WeekFields fields = WeekFields.ISO;
        return String.format(Locale.ROOT, "%04d-W%02d", date.get(fields.weekBasedYear()),
                date.get(fields.weekOfWeekBasedYear()));
    }

    boolean matches(String environment, long captured) {
        String value = environment == null ? "" : environment.toLowerCase(Locale.ROOT);
        return switch (kind) {
            case FOREST -> containsAny(value, "forest", "jungle", "taiga", "grove", "swamp", "mangrove");
            case DRY -> containsAny(value, "desert", "badlands", "savanna");
            case WATER -> containsAny(value, "ocean", "river", "beach", "shore", "lake");
            case SNOW -> containsAny(value, "snow", "ice", "frozen", "grove");
            case RAIN -> containsAny(value, "降水", "雷雨", "rain", "storm");
            case NIGHT -> {
                int hour = java.time.Instant.ofEpochMilli(captured)
                        .atZone(ZoneId.systemDefault()).getHour();
                yield hour >= 20 || hour < 6;
            }
        };
    }

    private static boolean containsAny(String value, String... candidates) {
        for (String candidate : candidates) if (value.contains(candidate)) return true;
        return false;
    }
}
