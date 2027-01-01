package dev.becerritoo.minemories.paper;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryResultTest {
    @Test void onlyReportsRealDeliveries() {
        var ok = new DiscordDelivery.Result(true, "");
        assertFalse(DeliveryResult.of(false, false, false, ok).message().contains("已交付打印照片"));
        var negative = DeliveryResult.of(true, true, false, ok, dev.becerritoo.minemories.common.FilmStock.MONO);
        assertTrue(negative.message().contains("打印照片"));
        assertFalse(negative.message().contains("即时相纸"));
        var failedPrint = DeliveryResult.of(true, false, true, ok);
        assertFalse(failedPrint.success());
        assertTrue(failedPrint.message().contains("已发布至 Discord"));
        assertFalse(failedPrint.message().contains("已交付打印照片"));
        var failedPublish = DeliveryResult.of(true, true, true, new DiscordDelivery.Result(false, "offline"));
        assertFalse(failedPublish.success());
        assertTrue(failedPublish.message().contains("已交付打印照片"));
        assertTrue(DeliveryResult.of(true, true, false, ok).success());
    }
}
