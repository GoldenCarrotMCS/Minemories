package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CaptureSettings.Focus;
import dev.becerritoo.minemories.common.CaptureSettings.Meter;
import dev.becerritoo.minemories.common.Optics.Mode;
import dev.becerritoo.minemories.common.PhotoProfile;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** 玩法说明、实拍判定和缺项提示共用同一组条件。 */
record ProfessionalCommission(LocalDate date, Brief brief) {
    private record Goal(String label, Predicate<PhotoProfile> matches) { }

    enum Brief {
        PORTRAIT("窗边肖像", "用人像预设，退开背景，手动对准近处的脸",
                new Goal("A 档", p -> p.optics().mode() == Mode.A),
                new Goal("F2 或 F2.8", p -> p.optics().aperture() <= 1),
                new Goal("中央重点", p -> p.settings().meter() == Meter.CENTER),
                new Goal("MF 1–3 m", p -> p.settings().focus() == Focus.MF
                        && p.settings().distance() >= 10 && p.settings().distance() <= 30)),
        ACTION("飞越终点", "用动作预设，跟住奔跑的伙伴",
                new Goal("S 档", p -> p.optics().mode() == Mode.S),
                new Goal("1/1000 s 或更快", p -> p.optics().denominator() >= 1000),
                new Goal("AF-C", p -> p.settings().focus() == Focus.AFC),
                new Goal("中央重点", p -> p.settings().meter() == Meter.CENTER)),
        LANDSCAPE("山海同框", "用风景预设，35 mm 镜头对焦到 5 m",
                new Goal("A 档", p -> p.optics().mode() == Mode.A),
                new Goal("F11 或 F16", p -> p.optics().aperture() >= 5),
                new Goal("矩阵测光", p -> p.settings().meter() == Meter.MATRIX),
                new Goal("MF 覆盖远景", p -> p.settings().focus() == Focus.MF && p.settings().distance() > 0
                        && p.settings().meters() >= p.optics().depthRange(p.settings().meters()).hyperfocal())),
        MANUAL("光影练习", "35 mm、ISO 100 可从 F4 和 1/125 s 起步",
                new Goal("M 档", p -> p.optics().mode() == Mode.M),
                new Goal("点测光", p -> p.settings().meter() == Meter.SPOT),
                new Goal("MF", p -> p.settings().focus() == Focus.MF),
                new Goal("达到安全快门", p -> p.optics().denominator() >= p.optics().handHeldSpeed()));

        final String title;
        final String tip;
        private final List<Goal> goals;

        Brief(String title, String tip, Goal... goals) {
            this.title = title;
            this.tip = tip;
            this.goals = List.of(goals);
        }

        String requirement() {
            return goals.stream().map(Goal::label).collect(Collectors.joining(" · "));
        }

        String missing(PhotoProfile profile) {
            var remaining = new ArrayList<String>();
            for (Goal goal : goals) if (!goal.matches().test(profile)) remaining.add(goal.label());
            return String.join(" · ", remaining);
        }
    }

    static ProfessionalCommission on(LocalDate date) {
        var briefs = Brief.values();
        return new ProfessionalCommission(date, briefs[Math.floorMod(date.toEpochDay(), briefs.length)]);
    }

    String key() { return date + "-pro"; }
}
