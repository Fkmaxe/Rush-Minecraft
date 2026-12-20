package fr.rush.paper;

import java.util.*;

public class CheatRulesCheck {
    static void check(boolean condition,String what){if(!condition)throw new AssertionError(what);}
    static void close(double a,double b,String what){if(Math.abs(a-b)>1e-9)throw new AssertionError(what+": "+a+" != "+b);}
    static final int NONE=Integer.MIN_VALUE;
    /** A world of solid cells; a lookup costs about what the server's chunk lookup does. */
    static final class World implements CheatRules.Solid {
        final Set<Long> cells=new HashSet<>();
        static long key(int x,int y,int z){return ((long)x&0x3FFFFFFL)<<38|((long)z&0x3FFFFFFL)<<12|((long)y&0xFFFL);}
        World add(int x,int y,int z){cells.add(key(x,y,z));return this;}
        World remove(int x,int y,int z){cells.remove(key(x,y,z));return this;}
        public boolean at(int x,int y,int z){return cells.contains(key(x,y,z));}
    }

    public static void main(String[] args) {
        // Distances, faces.
        close(CheatRules.distance(0.5,1.62,0.5,0,0,0),0.62,"inside the column, above the cell");
        close(CheatRules.distance(-4.5,0.5,0.5,0,0,0),4.5,"4.5 blocks west");
        close(CheatRules.distance(0.5,0.5,0.5,0,0,0),0,"inside");
        close(CheatRules.front(0.5,1.62,0.5,0,0,0,CheatRules.UP),0.62,"above the top face");
        close(CheatRules.front(0.5,1.62,0.5,0,0,0,CheatRules.DOWN),-1.62,"behind the bottom face");
        close(CheatRules.front(-0.25,0.5,0.5,0,0,0,CheatRules.WEST),0.25,"west of the west face");
        close(CheatRules.front(1.3,0.5,0.5,0,0,0,CheatRules.EAST),0.3,"east of the east face");
        close(CheatRules.front(0.5,0.5,-2,0,0,0,CheatRules.NORTH),2,"north");
        close(CheatRules.front(0.5,0.5,-2,0,0,0,CheatRules.SOUTH),-3,"south face behind");
        double[] moved=CheatRules.before(0.95,2,0.5,0,0,0,CheatRules.EAST,0.002);
        close(moved[0],1.002,"eye brought in front of the east face");close(moved[1],2,"same height");
        close(CheatRules.toBody(0,1.62,3,0,0,0),3-0.4,"hitbox grown by the border");

        // Lines of sight. The player stands at (0.5,0,0.5), his eye at 1.62.
        World open=new World();
        check(CheatRules.sees(0.5,1.62,0.5,2,0,0,CheatRules.WEST,NONE,NONE,NONE,open,false),"open ground: west face seen");
        check(!CheatRules.sees(0.5,1.62,0.5,2,0,0,CheatRules.EAST,NONE,NONE,NONE,open,true),"east face is behind the block");
        World wall=new World();
        for(int y=-2;y<=4;y++)for(int z=-3;z<=3;z++)wall.add(1,y,z);
        check(!CheatRules.sees(0.5,1.62,0.5,2,0,0,CheatRules.WEST,NONE,NONE,NONE,wall,true),"wall: west face hidden");
        check(!CheatRules.seesCell(0.5,1.62,0.5,2,0,0,NONE,NONE,NONE,wall,true),"wall: whole block hidden");
        // A hole in the wall above the target: its west face stays covered, its top face shows through the hole.
        wall.remove(1,1,0);
        check(!CheatRules.sees(0.5,1.62,0.5,2,0,0,CheatRules.WEST,NONE,NONE,NONE,wall,true),"a covered face stays hidden");
        check(CheatRules.sees(0.5,1.62,0.5,2,0,0,CheatRules.UP,NONE,NONE,NONE,wall,true),"through a hole: the top face");
        // Through the hole, only the edge of a face beside it shows: its center is hidden, the grid finds the edge.
        check(!CheatRules.sees(0.5,1.62,0.5,3,1,1,CheatRules.WEST,NONE,NONE,NONE,wall,false),"beside the hole: not at the center");
        check(CheatRules.sees(0.5,1.62,0.5,3,1,1,CheatRules.WEST,NONE,NONE,NONE,wall,true),"beside the hole: the near edge");
        check(CheatRules.seesCell(0.5,1.62,0.5,2,0,0,NONE,NONE,NONE,wall,true),"through a hole: the block");
        check(CheatRules.sees(0.5,1.62,0.5,2,1,0,CheatRules.WEST,NONE,NONE,NONE,wall,false),"the block behind the hole");
        // Grazing the open top of a solid cell goes through; the same line between two solid cells does not.
        World low=new World().add(1,0,0);
        check(CheatRules.clear(0.5,0.97,0.5,2.5,0.97,0.5,9,9,9,NONE,NONE,NONE,low),"grazing an open edge");
        low.add(1,1,0);
        check(!CheatRules.clear(0.5,0.97,0.5,2.5,0.97,0.5,9,9,9,NONE,NONE,NONE,low),"no shave between two solid cells");
        // Placing on top of a block: the new block (skipped) stands where the line ends.
        World tower=new World().add(0,0,0).add(0,1,0);
        check(CheatRules.sees(0.5,2.62,0.5,0,0,0,CheatRules.UP,0,1,0,tower,false),"the placed block does not hide its support");
        check(!CheatRules.sees(0.5,2.62,0.5,0,0,0,CheatRules.UP,NONE,NONE,NONE,tower,true),"another block on top hides it");
        // Bridging backwards: standing at the east edge of the last block, sneaking, the next one goes on its east face.
        World bridge=new World().add(0,0,0).add(-1,0,0).add(1,0,0);
        check(CheatRules.sees(1.1,1+1.27,0.5,0,0,0,CheatRules.EAST,1,0,0,bridge,false),"bridging: the east face of the edge block");
        // Breaking the block under one's feet; a buried block is hidden from above.
        World ground=new World();
        for(int x=-3;x<=3;x++)for(int z=-3;z<=3;z++)for(int y=-3;y<=-1;y++)ground.add(x,y,z);
        check(CheatRules.seesCell(0.5,1.62,0.5,0,-1,0,NONE,NONE,NONE,ground,false),"block under the feet");
        check(!CheatRules.seesCell(0.5,1.62,0.5,0,-3,0,NONE,NONE,NONE,ground,true),"buried block");
        check(CheatRules.seesCell(0.5,1.2,0.5,0,1,0,NONE,NONE,NONE,ground,true),"an eye inside the cell sees it");

        // Aim: Minecraft's yaw 0 looks south (+z), 90 west; pitch 90 straight down.
        double[] south=CheatRules.look(0,0),west=CheatRules.look(90,0),down=CheatRules.look(0,90);
        close(south[2],1,"yaw 0 is south");close(west[0],-1,"yaw 90 is west");close(down[1],-1,"pitch 90 is down");
        check(CheatRules.aims(0.5,2.62,0.5,down,0,0,0,CheatRules.UP,5),"looking down at the top face");
        check(!CheatRules.aims(0.5,2.62,0.5,CheatRules.look(0,-90),0,0,0,CheatRules.UP,5),"looking up");
        check(!CheatRules.aims(0.5,2.62,0.5,down,0,0,0,CheatRules.NORTH,5),"a side face is not clicked from straight above");
        check(!CheatRules.aims(0.5,1.62,-8,south,0,1,0,CheatRules.NORTH,5),"too far away");
        check(CheatRules.aims(0.5,1.62,-3,south,0,1,0,CheatRules.NORTH,5),"looking at the north face");

        // Knockback: a legit player in the air moves with the push, minus 0.026 a tick of air control; an anti-KB client
        // goes on strafing sideways.
        double[] xs=new double[8],zs=new double[8];
        double v=0.3-0.026;
        for(int i=3;i<8;i++){xs[i]=xs[i-1]+v;v=v*0.91-0.026;}
        check(CheatRules.knockback(1,0,0.3,xs,zs,8)>0.9,"legit knockback");
        double[] still=new double[8],side=new double[8];
        for(int i=0;i<8;i++)side[i]=0.2*i;
        check(CheatRules.knockback(1,0,0.3,still,side,8)<0.01,"anti-KB");
        check(Double.isNaN(CheatRules.knockback(1,0,0.3,still,side,1)),"one position: unknown");

        // Windows of results and clicks.
        CheatRules.Window window=new CheatRules.Window(10);
        for(int i=0;i<5;i++)window.add(true);
        check(!window.suspect(6,2.0/3),"5 results are too few");
        window.add(false);
        check(window.suspect(6,2.0/3),"5 of 6");
        for(int i=0;i<10;i++)window.add(false);
        check(window.flagged()==0&&window.size()==10,"old results leave the window");
        CheatRules.Clicks clicks=new CheatRules.Clicks();
        for(int tick=100;tick<120;tick++)for(int i=0;i<2;i++)clicks.add(tick);
        check(clicks.perSecond(119)==40,"40 clicks in the last second");
        check(clicks.perSecond(130)==18,"only the last 9 ticks remain");
        check(clicks.perSecond(200)==0,"long ago");

        // The shortcut through a cell's core changes nothing: the same answers as testing every cell the segment's box
        // holds against its shaved box, on random segments in a world 40 % solid.
        Random random=new Random(1);
        World dense=new World();
        for(int x=-6;x<=6;x++)for(int y=-6;y<=6;y++)for(int z=-6;z<=6;z++)if(random.nextDouble()<0.4)dense.add(x,y,z);
        int blocked=0;
        for(int run=0;run<20000;run++) {
            double ax=random.nextDouble()*8-4,ay=random.nextDouble()*8-4,az=random.nextDouble()*8-4;
            double bx=ax+random.nextDouble()*6-3,by=ay+random.nextDouble()*6-3,bz=az+random.nextDouble()*6-3;
            int tx=(int)Math.floor(bx),ty=(int)Math.floor(by),tz=(int)Math.floor(bz);
            boolean skipping=random.nextBoolean();
            int sx=skipping?tx+random.nextInt(3)-1:NONE,sy=skipping?ty+random.nextInt(3)-1:NONE,sz=skipping?tz+random.nextInt(3)-1:NONE;
            boolean fast=CheatRules.clear(ax,ay,az,bx,by,bz,tx,ty,tz,sx,sy,sz,dense);
            boolean slow=reference(ax,ay,az,bx,by,bz,tx,ty,tz,sx,sy,sz,dense);
            if(fast!=slow)throw new AssertionError("segment "+run+": "+fast+" != "+slow);
            if(!fast)blocked++;
        }
        check(blocked>2000&&blocked<18000,"random segments, some blocked: "+blocked);

        // Cost, as AntiCheat pays it: 5 positions at 3 eye heights, centers first, then whole faces, in a world 30 %
        // solid where many blocks are hidden (the worst case: every ray fails). Counted in cells looked at.
        World noise=new World();
        for(int x=-8;x<=8;x++)for(int y=-8;y<=8;y++)for(int z=-8;z<=8;z++)if(random.nextDouble()<0.3)noise.add(x,y,z);
        long[] looked={0};
        CheatRules.Solid counted=(x,y,z)->{looked[0]++;return noise.at(x,y,z);};
        double[][] eyes=new double[15][];
        int runs=20000;long worstCells=0,cells=0,worstTime=0,time=0;int seen=0;
        long[] perCheck=new long[runs];
        for(int run=0;run<runs;run++) {
            double px=random.nextDouble()-0.5,py=random.nextDouble()-0.5,pz=random.nextDouble()-0.5;
            for(int s=0;s<5;s++)for(int h=0;h<3;h++)eyes[s*3+h]=new double[]{px+s*0.12,py+CheatRules.EYES[h],pz-s*0.07};
            int tx=random.nextInt(9)-4,ty=random.nextInt(9)-4,tz=random.nextInt(9)-4;
            looked[0]=0;
            long start=System.nanoTime();
            boolean any=false;
            for(int pass=0;pass<2&&!any;pass++)for(double[] e:eyes) {
                if(any)break;
                if(CheatRules.distance(e[0],e[1],e[2],tx,ty,tz)>5)continue;
                any=CheatRules.seesCell(e[0],e[1],e[2],tx,ty,tz,NONE,NONE,NONE,counted,pass==1);
            }
            long spent=System.nanoTime()-start;
            perCheck[run]=looked[0];
            if(run>=runs/2){time+=spent;worstTime=Math.max(worstTime,spent);}
            cells+=looked[0];worstCells=Math.max(worstCells,looked[0]);
            if(any)seen++;
        }
        Arrays.sort(perCheck);
        double meanTime=time/1000.0/(runs/2.0);
        System.out.printf(Locale.ROOT,"PASS reach, faces, sight, aim, knockback, windows; core shortcut exact on 20000 segments (%d blocked)%n",blocked);
        System.out.printf(Locale.ROOT,"cost: %.1f µs per check on average, %.0f µs at worst; cells looked at: %.0f on average, %d at the 99th percentile, %d at worst (%d of %d blocks seen)%n",
            meanTime,worstTime/1000.0,cells/(double)runs,perCheck[runs*99/100],worstCells,seen,runs);
        check(worstCells<15000,"the work bucket expects at most about 15 000 cells per check: "+worstCells);
        check(meanTime<200,"a check must stay far below a millisecond");
    }

    /** Every cell in the segment's box but the eye's, the target and the skipped one, against its shaved box. */
    static boolean reference(double ax,double ay,double az,double bx,double by,double bz,int tx,int ty,int tz,int sx,int sy,int sz,World solid) {
        int ex=(int)Math.floor(ax),ey=(int)Math.floor(ay),ez=(int)Math.floor(az);
        double m=CheatRules.MARGIN;
        for(int x=(int)Math.floor(Math.min(ax,bx));x<=(int)Math.floor(Math.max(ax,bx));x++)
            for(int y=(int)Math.floor(Math.min(ay,by));y<=(int)Math.floor(Math.max(ay,by));y++)
                for(int z=(int)Math.floor(Math.min(az,bz));z<=(int)Math.floor(Math.max(az,bz));z++) {
                    if(x==ex&&y==ey&&z==ez||x==tx&&y==ty&&z==tz||x==sx&&y==sy&&z==sz||!solid.at(x,y,z))continue;
                    if(CheatRules.crosses(ax,ay,az,bx-ax,by-ay,bz-az,
                        x+(closed(x-1,y,z,tx,ty,tz,sx,sy,sz,solid)?0:m),y+(closed(x,y-1,z,tx,ty,tz,sx,sy,sz,solid)?0:m),z+(closed(x,y,z-1,tx,ty,tz,sx,sy,sz,solid)?0:m),
                        x+1-(closed(x+1,y,z,tx,ty,tz,sx,sy,sz,solid)?0:m),y+1-(closed(x,y+1,z,tx,ty,tz,sx,sy,sz,solid)?0:m),z+1-(closed(x,y,z+1,tx,ty,tz,sx,sy,sz,solid)?0:m)))return false;
                }
        return true;
    }
    static boolean closed(int x,int y,int z,int tx,int ty,int tz,int sx,int sy,int sz,World solid) {
        if(x==tx&&y==ty&&z==tz)return true;
        return !(x==sx&&y==sy&&z==sz)&&solid.at(x,y,z);
    }
}
