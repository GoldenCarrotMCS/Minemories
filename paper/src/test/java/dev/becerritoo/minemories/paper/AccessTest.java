package dev.becerritoo.minemories.paper;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.permissions.Permissible;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccessTest {
    private static Permissible user(String... nodes) {
        var granted = Set.of(nodes);
        return (Permissible) Proxy.newProxyInstance(Permissible.class.getClassLoader(),
                new Class<?>[]{Permissible.class}, (proxy, method, args) ->
                        method.getName().equals("hasPermission") && granted.contains(args[0]));
    }

    @Test void maximumWallSizeUsesTheExistingIndependentPermission() {
        assertEquals(Access.SIZE, Access.command("size"));
        var resize = user("minemories.use", "minemories.wall.size");
        assertTrue(Access.SIZE.allowed(resize));
        assertFalse(Access.PLACE.allowed(resize));
        assertFalse(Access.REMOVE.allowed(resize));
        assertFalse(Access.WALL_ADMIN.allowed(resize));
        assertFalse(Access.SIZE.allowed(user("minemories.use", "minemories.wall.place")));
        assertFalse(Access.SIZE.allowed(user("minemories.wall.size")));
    }

    @Test void oldNodesAndIndependentGrants() {
        var ordinary = user("minemories.use", "minemories.video.upload");
        assertFalse(Access.videoUpload(ordinary));
        assertFalse(ProjectionService.actions(ordinary).contains("play"));
        assertFalse(ProjectionService.actions(ordinary).contains("frame"));
        assertEquals(Access.GIFT, Access.command("gift"));
        assertTrue(ProjectionService.actions(ordinary).containsAll(Set.of("library", "rename")));
        assertFalse(ProjectionService.actions(user()).contains("rename"));
        assertFalse(ProjectionService.actions(ordinary).contains("gallery"));
        var recorder = user("minemories.use", "minemories.video.record", "minemories.video.upload");
        assertTrue(Access.videoUpload(recorder));
        assertFalse(Access.PLAY.allowed(recorder));
        var host = user("minemories.use", "minemories.video.play");
        assertFalse(Access.RECORD.allowed(host));
        assertTrue(ProjectionService.actions(host).contains("play"));
        assertTrue(ProjectionService.actions(host).containsAll(Set.of("frame", "gallery", "queue", "clear", "add", "next")));
        assertFalse(Access.videoUpload(user("minemories.video.record", "minemories.video.upload")));
        var moderator = user("minemories.admin.video");
        assertTrue(ProjectionService.actions(moderator).containsAll(Set.of("stop", "rename")));
        assertFalse(ProjectionService.actions(moderator).contains("play"));
        assertFalse(Access.command("reload").allowed(moderator));
        assertFalse(Access.command("payout").allowed(moderator));
        assertFalse(Access.command("payout").allowed(user("minemories.use", "minemories.task.commission")));
        assertTrue(Access.command("payout").allowed(user("minemories.admin.payout")));
        var photographer = user("minemories.use", "minemories.camera", "minemories.photo.shoot", "minemories.photo.save");
        assertTrue(Access.photoUpload(photographer, true, false));
        assertFalse(Access.photoUpload(photographer, true, true));
        assertEquals(Access.command("shoot"), Access.command("capture"));
        assertNull(Access.command("not-a-command"));
    }

    @Test void communityRolesDoNotGrantEditingOrProjectionImplicitly() {
        var reader = user("minemories.use", "minemories.photo.view", "minemories.press", "minemories.capsule", "minemories.festival");
        assertTrue(CommunityService.actions(Access.command("press"), reader).contains("submit"));
        assertFalse(CommunityService.actions(Access.PRESS, reader).contains("review"));
        assertFalse(CommunityService.actions(Access.PRESS, reader).contains("publish"));
        assertFalse(CommunityService.actions(Access.command("festival"), reader).contains("tour"));
        assertFalse(CommunityService.actions(Access.command("capsule"), reader).contains("project"));
        var host = user("minemories.use", "minemories.photo.view", "minemories.capsule", "minemories.video.play", "minemories.festival");
        assertTrue(CommunityService.actions(Access.FESTIVAL, host).contains("tour"));
        assertTrue(CommunityService.actions(Access.CAPSULE, host).contains("project"));
        assertTrue(CommunityService.actions(Access.PRESS, host).isEmpty());
        var editor = user("minemories.use", "minemories.photo.view", "minemories.press", "minemories.admin.press");
        assertTrue(CommunityService.actions(Access.PRESS, editor).containsAll(Set.of("pending", "review", "publish", "reject")));
        assertTrue(CommunityService.actions(Access.PRESS, user("minemories.use", "minemories.press")).isEmpty());
    }

    @Test void declaredDefaultsAndAdminInheritance() throws Exception {
        try (var input = getClass().getResourceAsStream("/plugin.yml")) {
            assertNotNull(input);
            var config = new YamlConfiguration();
            config.options().pathSeparator('/');
            config.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            for (Access access : Access.values()) {
                boolean admin = access.node.startsWith("minemories.admin.");
                String expected = admin || access == Access.RECORD || access == Access.PLAY ? "op" : "true";
                assertEquals(expected, config.getString("permissions/" + access.node + "/default"), access.node);
                if (admin) assertTrue(config.getBoolean("permissions/minemories.admin/children/" + access.node));
            }
        }
    }
}
