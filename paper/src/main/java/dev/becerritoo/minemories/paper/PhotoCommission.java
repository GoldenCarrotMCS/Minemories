package dev.becerritoo.minemories.paper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

/** 可领取的短期摄影委托规则，按服务器日期轮换。 */
record PhotoCommission(String key, String title, String description, String requirement,
                       int rewardAmount, Kind kind) {
    enum Kind { FOREST, WATER, RAIN, NIGHT }

    private static final List<PhotoCommission> ROTATION = List.of(
            new PhotoCommission("forest", "林地来信", "为自然学会拍一张绿色明信片",
                    "森林、丛林、针叶林或沼泽", 2, Kind.FOREST),
            new PhotoCommission("water", "水岸明信片", "记录一处能让旅人停步的水边景色",
                    "海洋、河流、湖泊或海滩", 2, Kind.WATER),
            new PhotoCommission("rain", "雨后街角", "在天气最有故事的时候按下快门",
                    "降水或雷雨天气", 3, Kind.RAIN),
            new PhotoCommission("night", "夜航灯火", "替夜行者留下安全的灯火",
                    "晚上 20:00 至次日 06:00", 1, Kind.NIGHT)
    );

    static PhotoCommission current(Instant now) {
        LocalDate date = now.atZone(ZoneId.systemDefault()).toLocalDate();
        int index = Math.floorMod((int) date.toEpochDay(), ROTATION.size());
        PhotoCommission base = ROTATION.get(index);
        return new PhotoCommission(date + "-" + base.key(), base.title(), base.description(),
                base.requirement(), base.rewardAmount(), base.kind());
    }

    boolean matches(String environment, long captured) {
        String value = environment == null ? "" : environment.toLowerCase(Locale.ROOT);
        return switch (kind) {
            case FOREST -> containsAny(value, "forest", "jungle", "taiga", "grove", "swamp", "mangrove");
            case WATER -> containsAny(value, "ocean", "river", "beach", "shore", "lake");
            case RAIN -> containsAny(value, "降水", "雷雨", "rain", "storm");
            case NIGHT -> {
                int hour = Instant.ofEpochMilli(captured).atZone(ZoneId.systemDefault()).getHour();
                yield hour >= 20 || hour < 6;
            }
        };
    }

    private static boolean containsAny(String value, String... candidates) {
        for (String candidate : candidates) if (value.contains(candidate)) return true;
        return false;
    }
}
