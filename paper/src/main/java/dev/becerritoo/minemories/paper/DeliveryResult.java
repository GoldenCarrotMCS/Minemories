package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.FilmStock;

/** 协议 6 只有一个成功标记；消息分别报告地图和 Discord 的实际结果。 */
record DeliveryResult(boolean success, String message) {
    static DeliveryResult of(boolean printRequested, boolean printed, boolean publish, DiscordDelivery.Result discord) {
        return of(printRequested, printed, publish, discord, FilmStock.INSTANT);
    }

    static DeliveryResult of(boolean printRequested, boolean printed, boolean publish, DiscordDelivery.Result discord,
                             FilmStock stock) {
        String message = "";
        if (printRequested) {
            if (!printed) message = "未能交付摄影作品。";
            else message = "已交付打印照片。";
        }
        if (publish) {
            message += (message.isEmpty() ? "" : " ") + (discord.success()
                    ? "已发布至 Discord。" : "Discord: " + discord.reason());
        }
        if (message.isEmpty()) message = "照片已处理，未请求打印。";
        return new DeliveryResult((!printRequested || printed) && (!publish || discord.success()), message);
    }
}
