package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoResize;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;

/** 数码成片参数。重新编辑总从传入的干净图像开始，不覆盖曝光数据。 */
record PhotoEdit(Style style, int ev, int warmth, int color, boolean balance, boolean hdr,
                 Crop crop, int x, int y) {
    enum Style {
        NATURAL("自然"), PORTRAIT("人像"), LANDSCAPE("风景"), NIGHT("夜景"), VIVID("鲜艳");
        final String title;
        Style(String title) { this.title = title; }
    }
    enum Crop {
        FULL("原幅",0,0), WIDE("16:9",16,9), STILL("3:2",3,2), SQUARE("方形",1,1), TALL("9:16",9,16);
        final String title;
        final int w,h;
        Crop(String title, int w, int h) { this.title = title; this.w = w; this.h = h; }
    }
    static final PhotoEdit NONE = new PhotoEdit(Style.NATURAL,0,0,0,false,false,Crop.FULL,0,0);
    PhotoEdit {
        if (style == null) style = Style.NATURAL;
        if (crop == null) crop = Crop.FULL;
        ev = Math.clamp(ev,-6,6);
        warmth = Math.clamp(warmth,-5,5);
        color = Math.clamp(color,-5,5);
        x = Math.clamp(x,-4,4);
        y = Math.clamp(y,-4,4);
    }
    PhotoEdit adjust(int field, int step) {
        return new PhotoEdit(field == 0 ? Style.values()[Math.floorMod(style.ordinal()+step,Style.values().length)] : style,
                ev + (field == 1 ? step : 0), warmth + (field == 2 ? step : 0), color + (field == 3 ? step : 0),
                balance ^ (field == 4), hdr ^ (field == 5),
                field == 6 ? Crop.values()[Math.floorMod(crop.ordinal()+step,Crop.values().length)] : crop,
                x + (field == 7 ? step : 0), y + (field == 8 ? step : 0));
    }
    Rectangle box(int w,int h) {
        if (crop == Crop.FULL) return new Rectangle(w,h);
        var r = PhotoResize.centerCrop(w,h,crop.w,crop.h);
        r.setLocation((w-r.width)*(x+4)/8,(h-r.height)*(y+4)/8);
        return r;
    }
    static BufferedImage read(byte[] png, int edge) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("png").next();
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
            reader.setInput(input,true,true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            if (w < 1 || h < 1 || w > 8192 || h > 8192 || (long)w*h > 33554432L) throw new IOException("尺寸过大");
            var params = reader.getDefaultReadParam();
            int skip = Math.max(1, Math.ceilDiv(Math.max(w,h),edge));
            params.setSourceSubsampling(skip,skip,0,0);
            return reader.read(0,params);
        } finally { reader.dispose(); }
    }
    static byte[] png(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        if (!ImageIO.write(image,"png",out)) throw new IOException();
        return out.toByteArray();
    }
    PhotoData render(PhotoData base) throws IOException {
        if (equals(NONE)) return base;
        var out = apply(read(base.pngBytes(),8192));
        return new PhotoData(png(out),out.getWidth(),out.getHeight(),base.capturedAtEpochMillis(),
                base.cameraCaptureToken(),null,base.exposure(),base.process());
    }
    // 只采中亮度的低色差点。大片蓝天或暖色灯光不作为中性参照。
    private double[] white(BufferedImage img) {
        double red=0,green=0,blue=0;
        int count=0;
        if (balance) for (int j=0;j<img.getHeight();j+=Math.max(1,img.getHeight()/96))
            for (int i=0;i<img.getWidth();i+=Math.max(1,img.getWidth()/128)) {
                int rgb=img.getRGB(i,j), r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
                if (g<40 || g>228 || Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))>28) continue;
                red+=r; green+=g; blue+=b; count++;
            }
        if (count<16) return new double[]{1,1,1};
        double avg=(red+green+blue)/3;
        return new double[]{Math.clamp(avg/red,.92,1.08),Math.clamp(avg/green,.92,1.08),Math.clamp(avg/blue,.92,1.08)};
    }

    BufferedImage apply(BufferedImage image) {
        var rect = box(image.getWidth(),image.getHeight());
        var img = image.getSubimage(rect.x,rect.y,rect.width,rect.height);
        var white = white(img);
        double exposure = Math.pow(2,ev/6.6);
        double tint = warmth * .034 + (style==Style.PORTRAIT ? .025 : style==Style.NIGHT ? -.02 : 0);
        int[] row = new int[rect.width];
        for (int j=0;j<rect.height;j++) {
            img.getRGB(0,j,row.length,1,row,0,row.length);
            for (int i=0;i<row.length;i++) {
                int rgb=row[i];
                double r=(rgb>>16&255)*white[0]*(1+tint),g=(rgb>>8&255)*white[1],b=(rgb&255)*white[2]*(1-tint);
                double l=.2126*r+.7152*g+.0722*b, t=Math.clamp(l/255,0,1);
                double bell=4*t*(1-t);
                double sat=1+color*.1, delta=0;
                if (hdr) delta+=bell*(36-64*t);
                switch (style) {
                    case NIGHT -> { delta+=bell*(26-33*t); sat-=.06*(1-t); }
                    case PORTRAIT -> { delta+=bell*(13-12*t); sat-=.065; }
                    case VIVID -> { sat+=.27; delta+=bell*24*(t-.48); }
                    case LANDSCAPE -> {
                        double sky=Math.clamp((b-r)/60,0,1)*Math.clamp((b-g)/22,0,1);
                        double foliage=Math.clamp((g-Math.max(r,b))/32,0,1);
                        sat+=.08+.17*sky+.21*foliage;
                        delta+=bell*(14*(t-.5)-7*sky+5*foliage);
                    }
                    default -> { }
                }
                double light=exposure*(l+delta);
                // 高光滚降，按最亮和最暗通道同时约束色度。
                if (exposure>1 && light>205) light=205+50*(light-205)/(light-155);
                light=Math.clamp(light,0,255);
                double peak=Math.max(r,Math.max(g,b))-l, floor=l-Math.min(r,Math.min(g,b));
                if (peak>0) sat=Math.min(sat,(255-light)/peak);
                if (floor>0) sat=Math.min(sat,light/floor);
                row[i]=(rgb&0xff000000) | channel(light+(r-l)*sat)<<16 | channel(light+(g-l)*sat)<<8 | channel(light+(b-l)*sat);
            }
            img.setRGB(0,j,row.length,1,row,0,row.length);
        }
        return img;
    }
    private static int channel(double v) { return Math.clamp(Math.round(v),0,255); }
}
