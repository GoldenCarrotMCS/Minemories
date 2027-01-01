package dev.becerritoo.minemories.client;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PhotoEditTest {
    private static BufferedImage image(int rgb){
        var image=new BufferedImage(160,90,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<90;y++)for(int x=0;x<160;x++)image.setRGB(x,y,rgb);
        return image;
    }
    @Test void stylesBalanceAndShoulder() {
        var base=PhotoEdit.NONE;
        var cast=image(0x907f75);
        int adjusted=base.adjust(4,1).apply(cast).getRGB(1,1);
        assertTrue((adjusted>>16&255)-(adjusted&255)<27);
        var hdr=base.adjust(5,1);
        assertTrue((hdr.apply(image(0x303030)).getRGB(1,1)&255)>48);
        assertTrue((hdr.apply(image(0xe0e0e0)).getRGB(1,1)&255)<224);
        for(int n=1;n<5;n++)assertNotEquals(0xff5070a0,base.adjust(0,n).apply(image(0x5070a0)).getRGB(1,1));
    }
    @Test void cropRerendersWithoutTouchingSourceOrToken() throws Exception {
        var data=PhotoEdit.png(image(0x557799));
        var photo=new PhotoData(data,160,90,42,"camera");
        var edit=PhotoEdit.NONE.adjust(6,3).adjust(7,4);
        assertEquals(70,edit.box(160,90).x);
        var out=edit.render(photo);
        assertEquals(90,out.width());
        assertEquals(90,out.height());
        assertEquals("camera",out.cameraCaptureToken());
        assertArrayEquals(data,photo.pngBytes());
        assertSame(photo,PhotoEdit.NONE.render(photo));
    }
    @Test void favoritesAndPresetsStayLocal(@TempDir Path dir)throws Exception {
        var file=Files.write(dir.resolve("one.png"),PhotoEdit.png(image(0x334455)));
        Files.write(dir.resolve("two.dng"),new byte[3]);
        assertEquals(java.util.List.of(file),LocalAlbum.list(dir,false));
        assertTrue(LocalAlbum.list(dir,true).isEmpty());
        Files.createFile(LocalAlbum.starFile(file));
        assertEquals(java.util.List.of(file),LocalAlbum.list(dir,true));
        var path=dir.resolve("settings.json");
        var config=ClientConfig.load(path);
        config.recipe=PhotoEdit.NONE.adjust(0,2);
        config.recipes[1]=config.recipe;
        config.save();
        assertEquals(config.recipe,ClientConfig.load(path).recipes[1]);
    }
}
