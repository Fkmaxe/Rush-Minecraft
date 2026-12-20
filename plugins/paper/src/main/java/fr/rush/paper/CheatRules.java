package fr.rush.paper;

/**
 * Anti-cheat geometry and counters, free of Bukkit so they can be checked alone: whether a client could reach and see
 * the block it clicked, how far its hit went, how much of a knockback its moves show. Every test leans towards the
 * player: a legit one is never refused, a refusal needs evidence that leaves no doubt.
 */
final class CheatRules {
    private CheatRules(){}

    /** Eye heights a client may have: standing, sneaking up to 1.13, sneaking from 1.14 (the server cannot tell). */
    static final double[] EYES={1.62,1.54,1.27};
    /** The same in water, where clients from 1.13 may swim with their eyes at 0.4. */
    static final double[] EYES_IN_WATER={1.62,1.54,1.27,0.4};
    /** Block faces, in the order of 1.9's EnumDirection: down, up, north, south, west, east. */
    static final int DOWN=0,UP=1,NORTH=2,SOUTH=3,WEST=4,EAST=5;
    /** Axis (0 x, 1 y, 2 z) and outward direction of each face. */
    private static final int[] AXIS={1,1,2,2,0,0},SIGN={-1,1,-1,1,-1,1};
    /** Points tried on a face, per axis: its center first, then a 5x5 grid reaching 0.02 from the edges. */
    private static final double[] GRID={0.5,0.02,0.98,0.26,0.74};
    /** Solid cells are shaved this much on their open sides: a line that only grazes an edge goes through. */
    static final double MARGIN=0.05;
    /** A hitbox seen by a client is this much larger than the entity (1.9's collision border). */
    static final double BORDER=0.1;

    /** The cells that stop a line of sight: full cubes that the client surely sees as the server does. */
    @FunctionalInterface interface Solid { boolean at(int x,int y,int z); }

    /** Distance from a point to a box. */
    static double distance(double px,double py,double pz,double minX,double minY,double minZ,double maxX,double maxY,double maxZ) {
        double dx=px<minX?minX-px:px>maxX?px-maxX:0,dy=py<minY?minY-py:py>maxY?py-maxY:0,dz=pz<minZ?minZ-pz:pz>maxZ?pz-maxZ:0;
        return Math.sqrt(dx*dx+dy*dy+dz*dz);
    }
    /** Distance from a point to the cell (x,y,z). */
    static double distance(double px,double py,double pz,int x,int y,int z){return distance(px,py,pz,x,y,z,x+1,y+1,z+1);}
    /** Distance from a point to the hitbox a client sees of a player standing at (x,y,z): 0.6 by 1.8, plus the border. */
    static double toBody(double px,double py,double pz,double x,double y,double z) {
        return distance(px,py,pz,x-0.3-BORDER,y-BORDER,z-0.3-BORDER,x+0.3+BORDER,y+1.8+BORDER,z+0.3+BORDER);
    }

    /** How far a point lies in front of a face of the cell (x,y,z), along its outward normal; negative behind its plane. */
    static double front(double px,double py,double pz,int x,int y,int z,int face) {
        double c,plane;
        switch(AXIS[face]){case 0:c=px;plane=x;break;case 1:c=py;plane=y;break;default:c=pz;plane=z;}
        return SIGN[face]>0?c-plane-1:plane-c;
    }
    /** The point moved along a face's normal until it stands `ahead` in front of its plane, when it is not already. */
    static double[] before(double px,double py,double pz,int x,int y,int z,int face,double ahead) {
        double shift=Math.max(0,ahead-front(px,py,pz,x,y,z,face))*SIGN[face];
        return new double[]{px+(AXIS[face]==0?shift:0),py+(AXIS[face]==1?shift:0),pz+(AXIS[face]==2?shift:0)};
    }

    /**
     * Whether some point of a face of the cell (x,y,z) can be seen from the eye: a straight line reaches it without
     * crossing a solid cell. The cell itself and the skipped one (where a block is being placed) never stop it. The
     * face must be in front of the eye. With `grid` false, only its center is tried: the fast path of legit clicks.
     */
    static boolean sees(double ex,double ey,double ez,int x,int y,int z,int face,int sx,int sy,int sz,Solid solid,boolean grid) {
        if(front(ex,ey,ez,x,y,z,face)<=0)return false;
        int axis=AXIS[face];
        // A solid cube against the face covers it whole.
        int nx=x+(axis==0?SIGN[face]:0),ny=y+(axis==1?SIGN[face]:0),nz=z+(axis==2?SIGN[face]:0);
        if(!(nx==sx&&ny==sy&&nz==sz)&&solid.at(nx,ny,nz))return false;
        // Just past the face, in the cell in front of it: the line must cross that cell too.
        double level=(axis==0?x:axis==1?y:z)+(SIGN[face]>0?1.001:-0.001);
        for(double u:GRID)for(double v:GRID) {
            if(!grid&&(u!=0.5||v!=0.5))return false;
            double px,py,pz;
            switch(axis){case 0:px=level;py=y+u;pz=z+v;break;case 1:px=x+u;py=level;pz=z+v;break;default:px=x+u;py=y+v;pz=level;}
            if(clear(ex,ey,ez,px,py,pz,x,y,z,sx,sy,sz,solid))return true;
        }
        return false;
    }
    /** Whether any face of the cell (x,y,z) is seen from the eye, as sees() tells. An eye inside the cell sees it. */
    static boolean seesCell(double ex,double ey,double ez,int x,int y,int z,int sx,int sy,int sz,Solid solid,boolean grid) {
        if(distance(ex,ey,ez,x,y,z)==0)return true;
        for(int face=0;face<6;face++)if(sees(ex,ey,ez,x,y,z,face,sx,sy,sz,solid,grid))return true;
        return false;
    }

    /**
     * Whether the segment from a to b crosses no solid cell, walking the cells it goes through. The cell of a (the eye),
     * the target and the skipped cell never stop it; a solid cell is shaved on its sides that do not touch another one.
     */
    static boolean clear(double ax,double ay,double az,double bx,double by,double bz,int tx,int ty,int tz,int sx,int sy,int sz,Solid solid) {
        int x=floor(ax),y=floor(ay),z=floor(az),endX=floor(bx),endY=floor(by),endZ=floor(bz);
        double dx=bx-ax,dy=by-ay,dz=bz-az;
        int stepX=dx>0?1:dx<0?-1:0,stepY=dy>0?1:dy<0?-1:0,stepZ=dz>0?1:dz<0?-1:0;
        double deltaX=stepX==0?Double.POSITIVE_INFINITY:Math.abs(1/dx),deltaY=stepY==0?Double.POSITIVE_INFINITY:Math.abs(1/dy),deltaZ=stepZ==0?Double.POSITIVE_INFINITY:Math.abs(1/dz);
        double nextX=stepX>0?(x+1-ax)/dx:stepX<0?(x-ax)/dx:Double.POSITIVE_INFINITY;
        double nextY=stepY>0?(y+1-ay)/dy:stepY<0?(y-ay)/dy:Double.POSITIVE_INFINITY;
        double nextZ=stepZ>0?(z+1-az)/dz:stepZ<0?(z-az)/dz:Double.POSITIVE_INFINITY;
        for(int i=0;i<256;i++) {
            if(i>0&&!(x==tx&&y==ty&&z==tz)&&!(x==sx&&y==sy&&z==sz)&&solid.at(x,y,z)&&stops(ax,ay,az,dx,dy,dz,x,y,z,tx,ty,tz,sx,sy,sz,solid))return false;
            if(x==endX&&y==endY&&z==endZ)return true;
            if(nextX<nextY&&nextX<nextZ){if(nextX>1)return true;x+=stepX;nextX+=deltaX;}
            else if(nextY<nextZ){if(nextY>1)return true;y+=stepY;nextY+=deltaY;}
            else{if(nextZ>1)return true;z+=stepZ;nextZ+=deltaZ;}
        }
        return true;
    }
    /**
     * Whether the segment goes through the inside of a solid cell, shaved by MARGIN on each side whose neighbor is
     * open. The target is a block to the client, so never open; the skipped cell was open before the block being
     * placed there. Most lines go through the cell's core: the neighbors are only looked at for one that grazes it.
     */
    private static boolean stops(double ax,double ay,double az,double dx,double dy,double dz,int x,int y,int z,int tx,int ty,int tz,int sx,int sy,int sz,Solid solid) {
        if(crosses(ax,ay,az,dx,dy,dz,x+MARGIN,y+MARGIN,z+MARGIN,x+1-MARGIN,y+1-MARGIN,z+1-MARGIN))return true;
        return crosses(ax,ay,az,dx,dy,dz,
            x+(closed(x-1,y,z,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN),y+(closed(x,y-1,z,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN),z+(closed(x,y,z-1,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN),
            x+1-(closed(x+1,y,z,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN),y+1-(closed(x,y+1,z,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN),z+1-(closed(x,y,z+1,tx,ty,tz,sx,sy,sz,solid)?0:MARGIN));
    }
    private static boolean closed(int x,int y,int z,int tx,int ty,int tz,int sx,int sy,int sz,Solid solid) {
        if(x==tx&&y==ty&&z==tz)return true;
        return !(x==sx&&y==sy&&z==sz)&&solid.at(x,y,z);
    }
    /** Whether the segment a + t·d, t in [0,1], goes through the inside of the box (touching it is not enough). */
    static boolean crosses(double ax,double ay,double az,double dx,double dy,double dz,double minX,double minY,double minZ,double maxX,double maxY,double maxZ) {
        double t0=0,t1=1,a,b,t;
        if(dx==0){if(ax<=minX||ax>=maxX)return false;}
        else{a=(minX-ax)/dx;b=(maxX-ax)/dx;if(a>b){t=a;a=b;b=t;}if(a>t0)t0=a;if(b<t1)t1=b;if(t0>=t1)return false;}
        if(dy==0){if(ay<=minY||ay>=maxY)return false;}
        else{a=(minY-ay)/dy;b=(maxY-ay)/dy;if(a>b){t=a;a=b;b=t;}if(a>t0)t0=a;if(b<t1)t1=b;if(t0>=t1)return false;}
        if(dz==0){if(az<=minZ||az>=maxZ)return false;}
        else{a=(minZ-az)/dz;b=(maxZ-az)/dz;if(a>b){t=a;a=b;b=t;}if(a>t0)t0=a;if(b<t1)t1=b;if(t0>=t1)return false;}
        return true;
    }
    private static int floor(double v){int i=(int)v;return v<i?i-1:i;}

    /** Where a client looks, from its yaw and pitch in degrees, as Minecraft computes it. */
    static double[] look(double yaw,double pitch) {
        double y=Math.toRadians(yaw),p=Math.toRadians(pitch);
        return new double[]{-Math.sin(y)*Math.cos(p),-Math.sin(p),Math.cos(y)*Math.cos(p)};
    }
    /**
     * Whether a client looking from the eye along `look` (a unit vector) could have clicked that face of the cell
     * (x,y,z): its line of sight meets the cell, grown by 0.1, within reach, and heads into that face.
     */
    static boolean aims(double ex,double ey,double ez,double[] look,int x,int y,int z,int face,double reach) {
        if(SIGN[face]*look[AXIS[face]]>-1e-3)return false; // Along the face or away from it.
        double g=0.1;
        return crosses(ex,ey,ez,look[0]*reach,look[1]*reach,look[2]*reach,x-g,y-g,z-g,x+1+g,y+1+g,z+1+g);
    }

    /**
     * How much of a knockback a player's moves show: his largest one-tick move along the push, over its horizontal
     * speed. In the air a legit client keeps at least about three quarters of it (its air control takes 0.026 a tick).
     * xs and zs hold his positions tick by tick from the hit; NaN without two of them.
     */
    static double knockback(double ux,double uz,double speed,double[] xs,double[] zs,int n) {
        if(n<2||speed<=0)return Double.NaN;
        double peak=Double.NEGATIVE_INFINITY;
        for(int i=1;i<n;i++)peak=Math.max(peak,(xs[i]-xs[i-1])*ux+(zs[i]-zs[i-1])*uz);
        return peak/speed;
    }

    /** The latest results of one check, flagged or not, and how many are flagged. */
    static final class Window {
        private final boolean[] flags;
        private int size,next,flagged;
        Window(int length){flags=new boolean[length];}
        void add(boolean flag) {
            if(size==flags.length){if(flags[next])flagged--;}else size++;
            flags[next]=flag;if(flag)flagged++;
            next=(next+1)%flags.length;
        }
        int size(){return size;}
        int flagged(){return flagged;}
        /** At least `min` results, and at least `share` of them flagged. */
        boolean suspect(int min,double share){return size>=min&&flagged>=Math.ceil(share*size-1e-9);}
        void clear(){size=next=flagged=0;java.util.Arrays.fill(flags,false);}
    }

    /** Clicks of the last second (20 ticks), counted per tick. */
    static final class Clicks {
        private final int[] ticks=new int[20],counts=new int[20];
        void add(int tick) {
            int i=Math.floorMod(tick,20);
            if(ticks[i]!=tick){ticks[i]=tick;counts[i]=0;}
            counts[i]++;
        }
        int perSecond(int now) {
            int sum=0;
            for(int i=0;i<20;i++)if(now-ticks[i]>=0&&now-ticks[i]<20)sum+=counts[i];
            return sum;
        }
    }
}
