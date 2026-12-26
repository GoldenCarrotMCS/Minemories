package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile;
import java.time.LocalDate;
import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

/** 只依据服务器快门快照评分。任务键与题材、分数和奖励配置解耦，重载不能再领一次。 */
final class Career {
    private Career() {}

    enum Subject {
        ANIMAL("动物肖像"), VILLAGER("村民日常"), MONSTER("怪物特写"), MOB("生物观察");
        final String title;
        Subject(String title) { this.title = title; }
    }

    record Rules(boolean enabled, Subject fixed, int distance, int minimum, int gold, int bonus) {
        Rules {
            if (distance < 4 || distance > 32 || minimum < 1 || minimum > 100
                    || gold < 1 || gold > 64 || bonus < 0 || bonus > 63 || gold + bonus > 64)
                throw new IllegalArgumentException("career 距离须为 4–32，合格分 1–100，基础金锭至少 1，奖金非负，总计最多 64");
        }

        static Rules load(ConfigurationSection config) {
            if (config.contains("career") && !config.isConfigurationSection("career")
                    || config.contains("career.enabled") && !config.isBoolean("career.enabled"))
                throw new IllegalArgumentException("请检查 career 配置和 enabled 开关");
            String name = config.getString("career.subject", "ROTATE").strip().toUpperCase(Locale.ROOT);
            Subject fixed;
            try { fixed = name.equals("ROTATE") ? null : Subject.valueOf(name); }
            catch (IllegalArgumentException bad) { throw new IllegalArgumentException("career.subject 须为 ROTATE、ANIMAL、VILLAGER、MONSTER 或 MOB"); }
            return new Rules(config.getBoolean("career.enabled", true), fixed, number(config, "max-distance", 16),
                    number(config, "min-score", 70), number(config, "gold", 3), number(config, "bonus", 2));
        }

        private static int number(ConfigurationSection config, String name, int fallback) {
            String path = "career." + name;
            if (config.contains(path) && !config.isInt(path)) throw new IllegalArgumentException(path + " 须为整数");
            return config.getInt(path, fallback);
        }

        Subject subject(LocalDate date) {
            var all = Subject.values();
            return fixed == null ? all[Math.floorMod(date.toEpochDay(), all.length)] : fixed;
        }

        int reward(int score) {
            return score < minimum ? 0 : gold + (score >= 90 ? bonus : 0);
        }
    }

    static String key(LocalDate day) { return day + "-career"; }

    record Grade(int composition, int focus, int exposure) {
        Grade {
            if (composition < 0 || composition > 40 || focus < 0 || focus > 35 || exposure < 0 || exposure > 25)
                throw new IllegalArgumentException("评分越界");
        }
        int total() { return composition + focus + exposure; }
        String summary() {
            return total() + " 分 · 构图 " + composition + "/40 · 合焦 " + focus + "/35 · 曝光 " + exposure + "/25";
        }
        String hint() {
            if (focus < 35) return "对准主体半按对焦，或用 MF 调整距离";
            if (composition < 40) return "调整距离或焦段，让主体占画面高度的 25%–70%";
            return "检查曝光补偿和光圈、快门、ISO 的组合";
        }
    }

    static Grade grade(PhotoProfile profile, double heightFraction, double depth) {
        if (!Double.isFinite(heightFraction) || heightFraction <= 0 || !Double.isFinite(depth) || depth <= 0)
            throw new IllegalArgumentException("无效主体");
        double size = Math.min(1, Math.min(heightFraction / .25, .70 / heightFraction));
        int composition = (int) Math.round(40 * size);
        var range = profile.optics().depthRange(profile.settings().meters());
        double miss = range.contains(depth) ? 0 : depth < range.near() ? range.near() / depth - 1 : depth / range.far() - 1;
        int focus = (int) Math.round(35 * Math.max(0, 1 - miss * 3));
        int exposure = (int) Math.round(Math.max(0, 25 - 6 * Math.abs(profile.exposureStops(0))));
        return new Grade(composition, focus, exposure);
    }
}
