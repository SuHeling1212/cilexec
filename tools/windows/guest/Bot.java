package com.follarce.fcl;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.awt.event.*;
import java.awt.*;
import java.util.List;

public final class Bot {
 static int[][][] edges;
 static int[] heights;
 static final int[] DX={16,0,-16,0}, DY={0,16,0,-16};
 static int num(Object v){return ((Number)v).intValue();}
 static int val(Map<?,?> g,String key){return num(g.get(key));}
 static int[] ints(Object a){return ((List<?>)a).stream().mapToInt(Bot::num).toArray();}
 static int[][] rows(Object a){return ((List<?>)a).stream().map(Bot::ints).toArray(int[][]::new);}
 static void load() throws Exception {
  var s=new Scanner(Path.of("map.txt"));
  int n=s.nextInt();
  edges=new int[n][][]; heights=new int[n];
  for(int i=0;i<n;i++){
   heights[i]=s.nextInt();edges[i]=new int[s.nextInt()][7];
   for(var e:edges[i]) for(int j=0;j<7;j++) e[j]=s.nextInt();
  }
  s.close();
 }
 static int trace(int x,int y,int id,int dx,int dy,boolean walk){
  double limit=0;
  for(int i=0;i<32;i++){
   double best=2;int[] hit=null;
   for(int[] e:edges[id]){
    int den=dy*e[2]-dx*e[3];if(den<=0)continue;
    int ax=x-e[0],ay=y-e[1],part=ax*dy-ay*dx;
    if(part<0||part>den)continue;
    double t=(double)(ax*e[3]-ay*e[2])/den;
    if(t>=limit&&t<best){best=t;hit=e;}
   }
   if(best>1)return id;
   if(walk&&hit[6]==11)return -2;
   id=hit[4]; if(id<0||walk&&hit[5]==1||heights[id]<48&&heights[id]>0)return -1;
   limit=best;
  }
  return -1;
 }
 record Pos(int x,int y,int area){}
 record Step(Pos p,int dir){}
 static int[] U=new int[36],V=new int[36];
 static {for(int a=0;a<36;a++){U[a]=(int)Math.round(1024*Math.cos(Math.toRadians(a*10)));V[a]=(int)Math.round(1024*Math.sin(Math.toRadians(a*10)));}}
 static int turn(int a,int b){return (b-a+54)%36-18;}
 static char rotate(int diff){return diff>0?'q':'e';}
 static int lastTick=-1,waiting=-1,sent=-1;
 static Map<Pos,Integer> route=new HashMap<>();
 static char remember(int a,Pos finish,Map<Pos,Step> parent){
  route.clear();
  Pos p=finish;
  while(parent.containsKey(p)){
   Step prev=parent.get(p);p=prev.p;route.put(p,prev.dir);
  }
  return move(a,route.get(p));
 }
 static char next(int x,int y,int id,int a,int[][] items){
  var parent=new HashMap<Pos,Step>();var queue=new ArrayDeque<Step>();var visited=new HashSet<Pos>();
  Pos first=new Pos(x,y,id);visited.add(first);queue.add(new Step(first,-1));
  while(!queue.isEmpty()){
   Step step=queue.removeFirst();Pos p=step.p;
   int aim=-1,cost=Integer.MAX_VALUE;
   for(int[] ob:items){
    if(ob[2]<=0)continue;
    int dx=ob[0]-p.x,dy=ob[1]-p.y,d=dx*dx+dy*dy;
    if(d==0||d>230*230||trace(p.x,p.y,p.area,dx,dy,false)<0)continue;
    int target=(int)Math.round(Math.toDegrees(Math.atan2(dy,dx))/10+36)%36;
    if(dx*U[a]+dy*V[a]>0&&Math.abs(dx*V[a]-dy*U[a])<22528)target=a;
    int score=d+Math.abs(turn(a,target))*250;
    if(score<cost){cost=score;aim=target;}
   }
   if(aim>=0){
    if(step.dir<0)return aim==a?' ':rotate(turn(a,aim));
    return remember(a,p,parent);
   }
   if(step.dir<0&&route.containsKey(first))return move(a,route.get(first));
   for(int dir=0;dir<4;dir++){
    int dx=DX[dir],dy=DY[dir];
    int area=trace(p.x,p.y,p.area,dx,dy,true);
    if(area==-2&&Arrays.stream(items).noneMatch(ob->ob[2]>0)){
     if(step.dir>=0)return remember(a,p,parent);
     return move(a,dir);
    }
    if(area<0||Math.abs(p.x)>4000||Math.abs(p.y)>3000)continue;
    var q=new Pos(p.x+dx,p.y+dy,area);
    if(visited.add(q)){parent.put(q,new Step(p,dir));queue.add(new Step(q,step.dir<0?dir:step.dir));}
   }
  }
  System.out.println("No path at "+first);return 'f';
 }
 static char move(int a,int dir){
  int near=((a+4)/9)%4;
  if(a%9!=0)return rotate(turn(a,near*9));
  return "wasd".charAt((dir-near+4)%4);
 }
 static long start=System.nanoTime(),prev;
 static PrintWriter log;
 public static void observe(List<Object> args){
  if(args.size()!=3||!(args.get(1) instanceof Map<?,?> g)||!g.containsKey("kills")||!g.containsKey("area"))return;
  try{
   if(edges==null){load();log=new PrintWriter(new FileWriter("bot.log",true),true);}
   int tick=val(g,"tick");if(tick==lastTick)return;lastTick=tick;
   int x=val(g,"x"),y=val(g,"y"),id=val(g,"area"),a=val(g,"angle")/10;
   int kills=val(g,"kills"),hp=val(g,"hp");
   if(waiting==a&&tick-sent<6)return;
   waiting=-1;
   char key=Boolean.TRUE.equals(g.get("open"))?next(x,y,id,a,rows(g.get("items"))):'f';
   long now=System.nanoTime()/1000000;
   log.println(now+" "+tick+" "+x+" "+y+" "+id+" "+a+" "+hp+" "+kills+" "+key);
   if(key=='q'||key=='e'){waiting=a;sent=tick;}
   prev=now;
   if(kills>=5&&!Files.exists(Path.of("second"))&&!Files.exists(Path.of("pull"))) Files.writeString(Path.of("pull"),""+tick);
   send(key);
  }catch(Exception ex){ex.printStackTrace();}
 }
 static void send(char k)throws Exception{
  if(Boolean.getBoolean("testSocket")){Files.writeString(Path.of("key"),lastTick+":"+k);return;}
  EventQueue.invokeLater(()->{
   for(Frame f:Frame.getFrames())if(f.isShowing()&&f.getTitle().equals("CilExec Pixel")){
    var view=((javax.swing.JFrame)f).getContentPane();
    if(!view.isFocusOwner()){f.toFront();view.requestFocusInWindow();}
    Toolkit.getDefaultToolkit().getSystemEventQueue().postEvent(new KeyEvent(view,KeyEvent.KEY_TYPED,System.currentTimeMillis(),0,0,k));
   }
  });
 }
 static PrintWriter frames; public static long last,opened;
 public static void frame(String s){
  if(!s.contains("E1M1"))return;
  try{
   long now=System.currentTimeMillis();
   if(opened==0)opened=now;
   if(frames==null)frames=new PrintWriter(new BufferedWriter(new FileWriter("frames.log",true)),true);
   frames.println(now+" "+s.substring(Math.max(0,s.length()-138)));
   if(s.contains("CLEARED / R")){Files.writeString(Path.of("done"),s.substring(s.length()-250));return;}
   if(s.contains("GAME OVER")){Files.writeString(Path.of("dead"),"dead");return;}
   if(!s.contains(" LIVE;")&&now-last>2000){last=now;send('t');}
  }catch(Exception e){e.printStackTrace();}
 }
}
