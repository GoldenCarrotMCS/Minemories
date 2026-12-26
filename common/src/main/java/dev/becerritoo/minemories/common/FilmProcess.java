package dev.becerritoo.minemories.common;

/** 数码暗房模拟显影时间改变造成的密度、反差和颗粒变化。保留底片标称 ISO。 */
public enum FilmProcess {
    PULL("减冲 −1", -1, .88, -.35),
    NORMAL("标准", 0, 1, 0),
    PUSH("迫冲 +1", 1, 1.13, .75);

    public final String label;
    public final int stops;
    final double contrast, grain;

    FilmProcess(String label, int stops, double contrast, double grain) {
        this.label = label;
        this.stops = stops;
        this.contrast = contrast;
        this.grain = grain;
    }

    public FilmProcess forStock(FilmStock stock) {
        return stock == FilmStock.INSTANT ? NORMAL : this;
    }
}
