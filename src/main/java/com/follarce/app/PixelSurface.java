package com.follarce.app;

import java.awt.*;
import java.awt.image.*;
import java.util.*;

// Generic display list with one immutable resource prefix per decoder. No application state or application-specific drawing.
final class PixelSurface {
    static final String START="\033P+CILPX;", END="\033\\";
    final int w,h;
    final String[][] commands;
    final Map<Integer,BufferedImage> images=new HashMap<>();
    static int number(String s){
        int v=Integer.parseInt(s);
        if(v < -65536 || v>65536)throw new IllegalArgumentException("coordinate");
        return v;
    }
    static int hex(String s,int i,int n){return Integer.parseInt(s,i,i+n,16);}
    PixelSurface(String data){this(data,null);}
    private PixelSurface(String data,PixelSurface prefix){
        if(data.length()>4000000)throw new IllegalArgumentException("frame size");
        String[] lines=data.split(";");
        if(lines.length>65536)throw new IllegalArgumentException("commands");
        var header=lines[0].split(" ");
        w=number(header[0]); h=number(header[1]);
        if(w<1||h<1||w>2048||h>2048)throw new IllegalArgumentException("resolution");
        int[] palette=new int[256];
        var list=new ArrayList<String[]>();
        if(prefix!=null){
            if(w!=prefix.w||h!=prefix.h)throw new IllegalArgumentException("prefix dimensions");
            images.putAll(prefix.images);
            Collections.addAll(list,prefix.commands);
        }
        int remaining=2000000;
        for(int i=1;i<lines.length;i++){
            var a=lines[i].split(" ",6);
            if(a[0].equals("P")){
                for(int j=0;j<256;j++)palette[j]=0xff000000|hex(a[1],6*j,6);
            }else if(a[0].equals("I")){
                int width=number(a[2]),height=number(a[3]);
                if(width<1||height<1||width>2048||height>2048||(remaining-=width*height)<0||a[4].length()!=width*height*2)
                    throw new IllegalArgumentException("bitmap");
                var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
                for(int x=0,k=0;x<width;x++)for(int y=0;y<height;y++,k+=2)
                    if(a[4].charAt(k)!='.')image.setRGB(x,y,palette[hex(a[4],k,2)]);
                images.put(number(a[1]),image);
            }else if(a[0].equals("B"))list.add(lines[i].split(" "));
            else list.add(a);
        }
        commands=list.toArray(String[][]::new);
    }
    void paint(Graphics2D g){
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.setColor(Color.BLACK);g.fillRect(0,0,w,h);
        for(var a:commands){
            int x=number(a[1]),y=number(a[2]);
            switch(a[0]){
                case "R" -> {g.setColor(new Color(Integer.parseInt(a[5])));g.fillRect(x,y,number(a[3]),number(a[4]));}
                case "T" -> {g.setFont(new Font("Monospaced",Font.BOLD,Math.clamp(number(a[3]),1,128)));g.setColor(new Color(Integer.parseInt(a[4])));g.drawString(a[5],x,y);}
                case "B" -> {
                    var image=Objects.requireNonNull(images.get(number(a[5])));
                    int u=number(a[6]),v=number(a[7]);
                    g.drawImage(image,x,y,x+number(a[3]),y+number(a[4]),u,v,u+number(a[8]),v+number(a[9]),null);
                }
                default -> throw new IllegalArgumentException("unknown drawing command");
            }
        }
    }
    BufferedImage software(){
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();try{paint(g);}finally{g.dispose();}return image;
    }
    // Split packets survive arbitrary TCP boundaries, including split escape sequences.
    static final class Decoder {
        final StringBuilder pending=new StringBuilder();
        boolean inside;
        PixelSurface current;
        private PixelSurface prefix;
        private String key;
        private PixelSurface decode(String packet){
            if(packet.equals("off")){prefix=null;key=null;return null;}
            int split=packet.indexOf(';')+1;
            if(packet.startsWith("K ",split)||packet.startsWith("U ",split)){
                String header=packet.substring(0,split);
                int next=packet.indexOf(';',split)+1;
                if(next<=split+3||next>split+68)throw new IllegalArgumentException("cache key");
                String id=packet.substring(split+2,next-1);
                if(packet.charAt(split)=='K'){
                    int end=packet.indexOf(";E;",next);
                    if(end<0)throw new IllegalArgumentException("prefix end");
                    prefix=new PixelSurface(header+packet.substring(next,end+1));
                    key=id;
                    next=end+3;
                }
                if(!id.equals(key))return null; // joining mid-stream: wait for next keyframe
                return new PixelSurface(header+packet.substring(next),prefix);
            }
            return new PixelSurface(packet);
        }
        String feed(String text){
            pending.append(text);
            var plain=new StringBuilder();
            while(true){
                String token=inside?END:START;
                int end=pending.indexOf(token);
                if(end<0){
                    if(!inside){
                        int esc=pending.lastIndexOf("\033");
                        int cut=esc>=0 && token.startsWith(pending.substring(esc))?esc:pending.length();
                        plain.append(pending,0,cut);pending.delete(0,cut);
                    }else if(pending.length()>4000000){pending.setLength(0);inside=false;current=null;}
                    break;
                }
                if(inside){
                    String data=pending.substring(0,end);
                    try{current=decode(data);}
                    catch(RuntimeException e){current=null;plain.append("Invalid pixel frame\r\n");}
                }else plain.append(pending,0,end);
                pending.delete(0,end+token.length());inside=!inside;
            }
            return plain.toString();
        }
    }
}
