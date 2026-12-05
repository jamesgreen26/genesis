package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.content.navigation.NavigationProjector;
import shipwrights.genesis.space.orbit.NavigationForecast.Point;

@Mod.EventBusSubscriber(modid=GenesisMod.MOD_ID, value=Dist.CLIENT, bus=Mod.EventBusSubscriber.Bus.MOD)
public final class NavigationProjectorRenderer implements BlockEntityRenderer<NavigationProjector> {
    public NavigationProjectorRenderer(BlockEntityRendererProvider.Context context) {}

    @SubscribeEvent public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(NavigationProjector.TYPE.get(),NavigationProjectorRenderer::new);
    }

    @Override public void render(NavigationProjector p,float partial,PoseStack stack,MultiBufferSource buffers,int light,int overlay) {
        var packet=p.frame;
        if (p.getLevel()==null || !GenesisMod.isSpaceDimension(p.getLevel()) || !OrbitalMode.enabled(p.getLevel().registryAccess().registryOrThrow(Celestial.REGISTRY_KEY))) return;
        boolean unavailable = packet==null || packet.path().points().isEmpty() || p.getLevel().getGameTime()-p.received>40;
        stack.pushPose(); stack.translate(.5,1.85,.5);
        var lines=buffers.getBuffer(RenderType.lines());
        for (int i=0;i<48;i++) {
            double angle=2*Math.PI*i/48, next=2*Math.PI*(i+1)/48;
            line(stack,lines,new Vector3d(1.5*Math.cos(angle),0,1.5*Math.sin(angle)),new Vector3d(1.5*Math.cos(next),0,1.5*Math.sin(next)),0x39798d);
        }
        if (unavailable) {
            captionPose(stack);
            caption(stack,buffers,"Forecast unavailable",0,0xffffce95);
            stack.popPose();
            return;
        }
        sphere(stack,lines,new Vector3d(),.09,0xb1edff);
        var points=packet.path().points();
        Vector3d last=null;
        for (var point:points) {
            var v=map(point,packet.range());
            if (last!=null) clipped(stack,lines,last,v,0x60ebff);
            last=v;
        }
        var ship=map(points.get(0),packet.range());
        var old=p.previous;
        if (old!=null && old.ship()==packet.ship() && old.primary().equals(packet.primary()) && old.range()==packet.range() && !old.path().points().isEmpty()
                && packet.cycling()==old.cycling() && Math.abs(packet.sky().since(old.sky())-(packet.cycling()?(packet.tick()-old.tick())/20d:0))<=.15) {
            double t=Math.min(1,(p.getLevel().getGameTime()-p.received+partial)/Math.max(1,packet.tick()-old.tick()));
            ship=map(old.path().points().get(0),old.range()).lerp(ship,t);
        }
        if (ship.length()<=1.5) sphere(stack,lines,ship,.045,0xffffff);
        for (var marker:packet.path().markers()) {
            var v=map(points.get(marker.point()),packet.range());
            if (v.length()<=1.5) sphere(stack,lines,v,.055,0xffbe69);
        }
        captionPose(stack);
        var font=Minecraft.getInstance().font;
        var primary=packet.primary().isEmpty()?"Inertial":font.plainSubstrByWidth(packet.primary(),120);
        caption(stack,buffers,primary+" · assumes no future thrust",0,0xffbdeaff);
        if (!packet.path().markers().isEmpty()) {
            var marker=packet.path().markers().get(0);
            String event=marker.kind()+" "+font.plainSubstrByWidth(marker.body(),120)+" +"+Math.round(points.get(marker.point()).time()*10)/10d+" s at sample";
            caption(stack,buffers,event,10,0xffffce95);
        }
        double end = points.get(points.size()-1).time();
        String status = packet.path().truncated() ? "Unresolved beyond here" : "Forecast ends";
        caption(stack,buffers,status+" +"+Math.round(end*10)/10d+" s",20,0xffffce95);
        stack.popPose();
    }

    private static void captionPose(PoseStack stack) {
        stack.translate(0,.38,0);
        stack.mulPose(stack.last().pose().getNormalizedRotation(new Quaternionf()).invert());
        stack.scale(-.009f,-.009f,.009f);
    }

    private static void caption(PoseStack stack,MultiBufferSource buffers,String label,int y,int color) {
        var font=Minecraft.getInstance().font;
        String text=font.plainSubstrByWidth(label,300);
        font.drawInBatch(text,-font.width(text)/2f,y,color,false,stack.last().pose(),buffers,Font.DisplayMode.NORMAL,0,LightTexture.FULL_BRIGHT);
    }

    private static Vector3d map(Point p,double range) { return new Vector3d(p.x()/range,p.y()/range,p.z()/range).mul(1.5); }

    private static void clipped(PoseStack pose,VertexConsumer out,Vector3d a,Vector3d b,int color) {
        var d=b.sub(a,new Vector3d()); double dd=d.lengthSquared();
        if (!(dd>0)) return;
        double closest=-a.dot(d)/dd, r2=a.fma(closest,d,new Vector3d()).lengthSquared();
        if (r2>=2.25) return;
        double half=Math.sqrt((2.25-r2)/dd),lo=Math.max(0,closest-half),hi=Math.min(1,closest+half);
        if (hi>lo) line(pose,out,a.fma(lo,d,new Vector3d()),a.fma(hi,d,new Vector3d()),color);
    }

    private static void sphere(PoseStack pose,VertexConsumer out,Vector3d centre,double r,int color) {
        for (int axis=0;axis<3;axis++) for (int i=0;i<16;i++) {
            double a=i*Math.PI/8,b=(i+1)*Math.PI/8;
            var x=new Vector3d(centre); var y=new Vector3d(centre);
            int j=(axis+1)%3,k=(axis+2)%3;
            x.setComponent(j,x.get(j)+r*Math.cos(a)).setComponent(k,x.get(k)+r*Math.sin(a));
            y.setComponent(j,y.get(j)+r*Math.cos(b)).setComponent(k,y.get(k)+r*Math.sin(b));
            line(pose,out,x,y,color);
        }
    }
    private static void line(PoseStack stack,VertexConsumer out,Vector3d a,Vector3d b,int color) {
        var pose=stack.last(); var n=new Vector3d(b).sub(a).mul(1,.45,1).normalize();
        for (var v:new Vector3d[]{a,b}) out.vertex(pose.pose(),(float)v.x,(float)(v.y*.45),(float)v.z)
                .color(color>>16&255,color>>8&255,color&255,220).normal(pose.normal(),(float)n.x,(float)n.y,(float)n.z).endVertex();
    }
}
