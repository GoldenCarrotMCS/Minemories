package dev.becerritoo.minemories.common;

import java.nio.ByteBuffer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WallPhotoTest {
    @Test void tileCoordinatesPartitionOnlyTheAuthorizedArea() {
        var wall=UUID.randomUUID();
        var crop=new java.awt.Rectangle(222,47,2301,1589);
        int total=0;
        for(int i=0;i<16;i++){
            var request=new WallPhoto.Tile(34,wall,i,56);
            assertEquals(request,WallPhoto.Tile.decode(request.encode()));
            assertNull(WallPhoto.Request.decode(request.encode()));
            var region=request.region(crop);
            assertTrue(crop.contains(region));
            total+=region.width*region.height;
            for(int j=0;j<i;j++)assertFalse(region.intersects(new WallPhoto.Tile(34,wall,j,56).region(crop)));
        }
        assertEquals(crop.width*crop.height,total);
        var bad=new WallPhoto.Tile(34,wall,0,56).encode();
        bad[36]=16;
        assertNull(WallPhoto.Tile.decode(bad));
    }

    @Test void printRequestBindsTheActualMapAndDisplayWithoutAcceptingCropCoordinates() {
        for (UUID frame : new UUID[]{WallPhoto.PrintRequest.HAND, UUID.randomUUID()}) {
            var request = new WallPhoto.PrintRequest(123, 912, frame, -24761, 17);
            var bytes = request.encode();
            assertEquals(42, bytes.length);
            assertEquals(request, WallPhoto.PrintRequest.decode(bytes));
            assertNull(WallPhoto.Request.decode(bytes));
            assertNull(WallPhoto.PrintRequest.decode(java.util.Arrays.copyOf(bytes, 41)));
            assertNull(WallPhoto.PrintRequest.decode(java.util.Arrays.copyOf(bytes, 43)));
            assertNull(WallPhoto.PrintRequest.decode(ByteBuffer.wrap(bytes.clone()).putInt(10, -1).array()));
            bytes[1] = Protocol.WALL_REQUEST;
            assertNull(WallPhoto.PrintRequest.decode(bytes));
        }
    }

    @Test void fineLinesContributeEvenWhenTheyFallBetweenOutputSamples() {
        var lines = new java.awt.image.BufferedImage(256, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < lines.getWidth(); x += 8)
            for (int y = 0; y < lines.getHeight(); y++) lines.setRGB(x, y, 0xffffff);
        var result = PhotoResize.rgb(lines, 32, 8);
        for (int x = 0; x < result.getWidth(); x++) assertEquals(32, result.getRGB(x, 3) & 255, 2);
        assertThrows(IllegalArgumentException.class, () -> PhotoResize.rgb(lines, 0, 0));
    }

    @Test void wallLimitsAndDiscovery() {
        UUID wall = UUID.randomUUID(), photo = UUID.randomUUID();
        for (int[] row : new int[][]{{1,1,128},{4,4,512},{10,6,1280},{16,9,1920},{9,16,1920},{16,12,1440},{16,16,1080},
                {64,36,1920},{36,64,1920},{64,64,1080},{1,64,1920}}) {
            var tag = new WallPhoto.Tag(wall, photo, row[0], row[1]);
            assertEquals(tag, WallPhoto.Tag.parse(tag.marker()));
            assertEquals(row[2], tag.legacyLimit());
            assertTrue(tag.accepts(row[2]));
            assertEquals(128, tag.tier(90));
            assertEquals(tag.limit(), tag.tier(3000));
            assertTrue(tag.accepts(tag.limit()));
            assertFalse(tag.accepts(tag.limit() + 1));
        }
        assertThrows(IllegalArgumentException.class, () -> new WallPhoto.Tag(wall, photo, 65, 1));
        assertNull(WallPhoto.Tag.parse(WallPhoto.PREFIX + wall + "/" + photo + "/1/65"));
        var square = new WallPhoto.Tag(wall, photo, 4, 4);
        assertEquals(1024, square.tier(800));
        assertEquals(1080, square.tier(1200));
        assertFalse(square.accepts(800));
        assertEquals(1920, new WallPhoto.Tag(wall, photo, 8, 4).tier(1500));
        assertNull(WallPhoto.Tag.parse("minemories:wall/1/bad"));
        var request = new WallPhoto.Request(17, wall, 512, -4L);
        assertEquals(request, WallPhoto.Request.decode(request.encode()));
        assertNull(WallPhoto.Request.decode(new WallPhoto.Request(17, wall, 2048, 0).encode()));
    }

    @Test void rejectsLateMixedTruncatedAndOversizeFragmentsWithoutLosingProgress() {
        byte[] data = new byte[Protocol.CHUNK_BYTES + 17];
        data[0] = 1;
        data[data.length - 1] = 2;
        var stream = new WallPhoto.Stream(42);
        var start = WallPhoto.part(42, 5, data, 0);
        var end = WallPhoto.part(42, 5, data, Protocol.CHUNK_BYTES);
        assertTrue(start.length <= Protocol.MAX_PACKET_BYTES);
        assertNull(stream.accept(end));
        assertNull(stream.accept(WallPhoto.part(41, 5, data, 0)));
        assertNull(stream.accept(ByteBuffer.wrap(start.clone()).putInt(18, WallPhoto.MAX_BYTES + 1).array()));
        assertNull(stream.accept(start));
        assertNull(stream.accept(start));
        assertNull(stream.accept(WallPhoto.part(42, 6, data, Protocol.CHUNK_BYTES)));
        assertNull(stream.accept(java.util.Arrays.copyOf(end, end.length - 1)));
        assertArrayEquals(data, stream.accept(end));
        assertNull(stream.accept(end));
        var hit = new WallPhoto.Stream(43);
        assertEquals(0, hit.accept(WallPhoto.part(43, 5, new byte[0], 0)).length);
        assertEquals(5, hit.revision());
    }
}
