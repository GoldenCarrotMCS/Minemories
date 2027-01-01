package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 本机成片浏览器，绝不构造拍摄令牌，也不提供网络提交。 */
final class LocalAlbum extends Screen {
    private static final Identifier ID=Identifier.fromNamespaceAndPath("minemories","local_album");
    private List<Path> files=List.of();
    private int index,w,h,ticket;
    private boolean registered, favorites, busy, play;
    private long advance;
    private String message="正在读取本机相册…";
    private Button star,filter,show;
    LocalAlbum(){super(Component.literal("MIRA · 本机相册"));}

    static Path starFile(Path file){return file.resolveSibling(file.getFileName()+".favorite");}
    static List<Path> list(Path dir,boolean starred) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try(var paths=Files.list(dir)){
            return paths.filter(p->p.getFileName().toString().endsWith(".png"))
                .filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                .filter(p->!starred || Files.isRegularFile(starFile(p),LinkOption.NOFOLLOW_LINKS))
                .sorted(java.util.Comparator.reverseOrder()).limit(2000).toList();
        }
    }

    private void scan(){
        Path dir=minecraft.gameDirectory.toPath().resolve("screenshots/minemories");
        busy=true;
        int key=++ticket;
        boolean only=favorites;
        CompletableFuture.supplyAsync(()->{
            try{return list(dir,only);}catch(IOException ex){throw new UncheckedIOException(ex);}
        },net.minecraft.util.Util.ioPool()).whenComplete((items,error)->minecraft.execute(()->{
            if(key!=ticket || minecraft.gui.screen()!=this)return;
            busy=false;
            files=error==null ? items : List.of();
            index=Math.min(index,Math.max(0,files.size()-1));
            if(files.isEmpty()){
                clear();
                message=error!=null?"无法读取目录":favorites?"暂无收藏":"暂无本地 PNG";
            } else load(false);
        }));
    }
    private void clear(){
        if(registered)minecraft.getTextureManager().release(ID);
        registered=false;
    }
    private void buttonMove(int step){
        if(files.isEmpty())return;
        index=Math.floorMod(index+step,files.size());
        load(false);
    }
    private void load(boolean editor){
        if(files.isEmpty())return;
        busy=true;
        int key=++ticket;
        Path file=files.get(index);
        message="读取中…";
        var cache=ClientMedia.current(minecraft);
        CompletableFuture.supplyAsync(()->{
            try{
                if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>160L*1024*1024)
                    throw new IOException();
                if (!editor) return cache.preview(file);
                byte[] bytes=Files.readAllBytes(file);
                var reader=javax.imageio.ImageIO.getImageReadersByFormatName("png").next();
                try(var in=new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                    reader.setInput(in,true,true);
                    int width=reader.getWidth(0), height=reader.getHeight(0);
                    if(width<1 || height<1 || width>8192 || height>8192 || (long)width*height>33554432L)
                        throw new IOException();
                    return new PhotoData(bytes,width,height,0);
                } finally {reader.dispose();}
            }catch(IOException e){throw new UncheckedIOException(e);}
        },net.minecraft.util.Util.ioPool()).whenComplete((photo,error)->minecraft.execute(()->{
            if(key!=ticket || minecraft.gui.screen()!=this)return;
            busy=false;
            try{
                if(error!=null)throw new IOException();
                if(editor){
                    play=false;
                    minecraft.gui.setScreen(new EditScreen(this,photo,photo,PhotoEdit.NONE,result->{
                        minecraft.gui.setScreen(this);
                        CompletableFuture.supplyAsync(()->{
                            try {
                                return PhotoStorage.writeUnique(file.getParent(),file.getFileName().toString().replace(".png","_edit"),
                                        result.photo().pngBytes());
                            } catch(IOException e){throw new UncheckedIOException(e);}
                        },net.minecraft.util.Util.ioPool()).whenComplete((saved,problem)->minecraft.execute(()->{
                            if(minecraft.player!=null)minecraft.player.sendSystemMessage(Component.literal(problem==null
                                    ?"已另存修图副本，原文件未改动":"无法保存修图副本"));
                            if(minecraft.gui.screen()==this && problem==null)scan();
                        }));
                    }));
                    return;
                }
                var image=NativeImage.read(photo.pngBytes());
                w=image.getWidth();h=image.getHeight();
                minecraft.getTextureManager().register(ID,new DynamicTexture(()->"MIRA album",image));
                registered=true;
                message=(index+1)+"/"+files.size()+" · "+file.getFileName();
                star.setMessage(Component.literal(Files.exists(starFile(file))?"取消收藏":"收藏"));
                advance=System.nanoTime()+5_000_000_000L;
            }catch(IOException e){
                clear();message="图片不可读 · 请翻页";play=false;
            }
        }));
    }
    private Button button(int n,String title,Runnable action){
        int span=(width-8)/7;
        return addRenderableWidget(Button.builder(Component.literal(title),b->{if(!busy)action.run();})
                .bounds(4+n*span,height-24,span-1,20).build());
    }
    @Override protected void init(){
        button(0,"上一张",()->buttonMove(-1));
        button(1,"下一张",()->buttonMove(1));
        star=button(2,"收藏",()->{
            if(files.isEmpty())return;
            var file=starFile(files.get(index));
            try{
                if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))Files.createFile(file);
                else if(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) && Files.size(file)==0)Files.delete(file);
                scan();
            }catch(IOException e){message="无法修改收藏";}
        });
        filter=button(3,favorites?"全部":"只看收藏",()->{
            favorites=!favorites;index=0;
            filter.setMessage(Component.literal(favorites?"全部":"只看收藏"));scan();
        });
        show=button(4,play?"暂停":"轮播",()->{
            play=!play;advance=System.nanoTime()+5_000_000_000L;
            show.setMessage(Component.literal(play?"暂停":"轮播"));
        });
        button(5,"修图另存",()->load(true));
        button(6,"关闭",this::onClose);
        addRenderableWidget(Button.builder(Component.literal("缓存"), b -> {
            play=false;
            minecraft.gui.setScreen(new CacheSettings(this));
        }).bounds(width-50,2,46,16).build());
        scan();
    }
    @Override public void tick(){if(play && !busy && System.nanoTime()>=advance)buttonMove(1);}
    @Override public void removed(){ticket++;clear();}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float dt){
        super.extractRenderState(g,mx,my,dt);
        g.centeredText(font,font.plainSubstrByWidth(message,Math.max(1,width-106)),width/2,7,0xffa3f3d1);
        if(!registered || height<52)return;
        double scale=Math.min((width-10)/(double)w,(height-50)/(double)h);
        int dw=Math.max(1,(int)(w*scale)),dh=Math.max(1,(int)(h*scale));
        g.blit(RenderPipelines.GUI_TEXTURED,ID,(width-dw)/2,20+(height-50-dh)/2,0,0,dw,dh,w,h,w,h);
    }
}
