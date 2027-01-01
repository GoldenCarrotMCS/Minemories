package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 回放页的非破坏性编辑，缩图和原尺寸分别渲染，取消时返回同一张回放。 */
final class EditScreen extends Screen {
    private static final Identifier ID = Identifier.fromNamespaceAndPath("minemories","edit");
    private final Screen parent;
    private final PhotoData base, original;
    private final Consumer<Result> callback;
    record Result(PhotoData photo, PhotoEdit edit) { }
    private PhotoEdit edit;
    private int slot, generation, w, h, top;
    private boolean compare, registered, busy, running, dirty;
    private String message = "";
    private Button compareButton, preset;
    private final Button[] labels = new Button[9];

    EditScreen(Screen parent, PhotoData base, PhotoData original, PhotoEdit edit, Consumer<Result> callback) {
        super(Component.literal("MIRA · 数码修图"));
        this.parent = parent;
        this.base = base;
        this.original = original;
        this.callback = callback;
        this.edit = edit;
    }

    private Button button(int x,int y,int width,String title,Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(title), b -> {
            if (!busy) action.run();
        }).bounds(x,y,width,18).build());
    }

    @Override protected void init() {
        top = height - 83;
        int cell = (width - 8) / 3;
        for (int i=0;i<9;i++) {
            int n=i, x=4+i%3*cell, y=top+i/3*20;
            button(x,y,17,"−",()->change(edit.adjust(n,-1)));
            labels[i]=button(x+18,y,cell-38,"",()->change(edit.adjust(n,1)));
            button(x+cell-19,y,17,"+",()->change(edit.adjust(n,1)));
        }
        int span = (width-8)/5;
        compareButton=button(4,4,span,"看原片",()->{compare=!compare; refresh();});
        button(6+span,4,span,"重置",()->change(PhotoEdit.NONE));
        button(width-span-4,4,span,"返回",this::onClose);
        preset=button(4,top+61,span-2,"预设 "+(slot+1),()->{
            slot=(slot+1)%3;
            preset.setMessage(Component.literal("预设 "+(slot+1)));
        });
        button(4+span,top+61,span-2,"存入",()->{
            var config=MinemoriesClient.config();
            config.recipes[slot]=edit;
            config.save();
            message="已存入预设 "+(slot+1);
        });
        button(4+span*2,top+61,span-2,"读取",()->{
            var saved=MinemoriesClient.config().recipes[slot];
            if (saved==null) message="空预设"; else change(saved);
        });
        button(4+span*3,top+61,span-2,"设为默认",()->{
            var config=MinemoriesClient.config();
            config.recipe=edit;
            config.save();
            message="后续拍摄使用当前参数";
        });
        button(4+span*4,top+61,span-2,base.cameraCapture()?"应用":"另存",this::finish);
        refresh();
    }

    private void change(PhotoEdit next) { edit=next; compare=false; refresh(); }
    private void refresh() {
        String[] values={edit.style().title,"曝光 "+edit.ev(),"色温 "+edit.warmth(),"色彩 "+edit.color(),
                edit.balance()?"白平衡 自动":"白平衡 原样",edit.hdr()?"HDR 开":"HDR 关",edit.crop().title,
                "水平 "+edit.x(),"垂直 "+edit.y()};
        for(int i=0;i<9;i++) labels[i].setMessage(Component.literal(values[i]));
        compareButton.setMessage(Component.literal(compare?"看成片":"看原片"));
        generation++;
        if (running) { dirty=true; return; }
        int ticket=generation;
        running=true;
        var choice=edit;
        boolean raw=compare;
        message="生成预览…";
        CompletableFuture.supplyAsync(()->{
            try {
                var thumb=PhotoEdit.read((raw ? original : base).pngBytes(),960);
                if (!raw) return PhotoEdit.png(choice.apply(thumb));
                var box=choice.box(thumb.getWidth(),thumb.getHeight());
                return PhotoEdit.png(thumb.getSubimage(box.x,box.y,box.width,box.height));
            } catch (IOException e) {throw new UncheckedIOException(e);}
        },net.minecraft.util.Util.ioPool()).whenComplete((bytes,error)->minecraft.execute(()->{
            running=false;
            if (minecraft.gui.screen()!=this || busy) return;
            if (dirty) {dirty=false;refresh();return;}
            if (ticket!=generation) return;
            try {
                if(error!=null) throw new IOException();
                var pixels=NativeImage.read(bytes);
                w=pixels.getWidth();h=pixels.getHeight();
                minecraft.getTextureManager().register(ID,new DynamicTexture(()->"MIRA edit",pixels));
                registered=true;
                var box=choice.box(base.width(),base.height());
                message=raw?"原片 · 未调色":"成片 "+box.width+"×"+box.height;
            } catch(IOException e){message="无法生成预览";}
        }));
    }

    private void finish() {
        busy=true;
        message="生成全尺寸成片…";
        var choice=edit;
        CompletableFuture.supplyAsync(()->{
            try {return choice.render(base);} catch(IOException e){throw new UncheckedIOException(e);}
        },net.minecraft.util.Util.ioPool()).whenComplete((photo,error)->minecraft.execute(()->{
            if(minecraft.gui.screen()!=this)return;
            busy=false;
            if(error!=null){message="修图失败，原片已保留";return;}
            callback.accept(new Result(photo,choice));
        }));
    }

    @Override public void onClose(){minecraft.gui.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void removed(){
        generation++;
        if(registered) minecraft.getTextureManager().release(ID);
        registered=false;
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta){
        super.extractRenderState(g,mx,my,delta);
        g.centeredText(font,font.plainSubstrByWidth(message,(width-8)*2/5-6),width*3/5,9,0xffa3f3d1);
        if(!registered || top<=28)return;
        double scale=Math.min((width-8)/(double)w,(top-28)/(double)h);
        int dw=Math.max(1,(int)(w*scale)),dh=Math.max(1,(int)(h*scale));
        g.blit(RenderPipelines.GUI_TEXTURED,ID,(width-dw)/2,24+(top-28-dh)/2,0,0,dw,dh,w,h,w,h);
    }
}
