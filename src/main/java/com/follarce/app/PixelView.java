package com.follarce.app;

import java.awt.*;
import java.awt.image.*;
import javax.swing.*;

final class PixelView extends JPanel {
    private static final long serialVersionUID = 1L;
    transient PixelSurface current;
    private transient PixelSurface drawn;
    private transient VolatileImage surface;
    private transient BufferedImage fallback;
    @Override protected void paintComponent(Graphics graphics){
        var frame=current;
        if(frame==null){super.paintComponent(graphics);return;}
        var cfg=getGraphicsConfiguration();
        Graphics2D g=(Graphics2D)graphics.create();
        try{
            g.setColor(Color.BLACK);g.fillRect(0,0,getWidth(),getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            double scale=Math.min((double)getWidth()/frame.w,(double)getHeight()/frame.h);
            int w=(int)(frame.w*scale),h=(int)(frame.h*scale),x=(getWidth()-w)/2,y=(getHeight()-h)/2;
            if(frame!=drawn)fallback=null;
            for(int i=0;i<3 && cfg!=null;i++){
                if(surface==null||surface.getWidth()!=frame.w||surface.getHeight()!=frame.h){
                    if(surface!=null)surface.flush();
                    surface=cfg.createCompatibleVolatileImage(frame.w,frame.h);drawn=null;
                }
                int state=surface.validate(cfg);
                if(state==VolatileImage.IMAGE_INCOMPATIBLE){surface.flush();surface=null;continue;}
                if(state==VolatileImage.IMAGE_RESTORED||drawn!=frame){
                    var ctx=surface.createGraphics();
                    try{frame.paint(ctx);}finally{ctx.dispose();}
                    drawn=frame;
                }
                boolean complete=g.drawImage(surface,x,y,w,h,null);
                if(complete&&!surface.contentsLost()){

                    return;
                }
                drawn=null;
            }
            if(fallback==null)fallback=frame.software();
            g.drawImage(fallback,x,y,w,h,null);
        }catch(RuntimeException e){current=null;repaint();}
        finally{g.dispose();}
    }
}
