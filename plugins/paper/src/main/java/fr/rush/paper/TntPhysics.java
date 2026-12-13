package fr.rush.paper;

/**
 * TNT physics of the TNTFuncraft plugin (Spigot 1.8.8). A player near the TNT flies where he looks, as fast as the
 * 1.8 explosion damage over a divisor, at a fixed upward speed; every player in range also gets the vanilla push,
 * weaker with distance and behind blocks. Pure functions, checked without a server.
 */
final class TntPhysics {
    private TntPhysics() {}
    /** A TNT explosion (power 4) reaches entities up to twice its power from its center. */
    static final double RANGE=8;
    /** Largest speed per axis that a 1.8/1.9 client reads from a velocity packet. */
    static final double MAX_AXIS=3.9;
    /** Client physics per tick: gravity, vertical drag, then horizontal friction in the air or on common blocks. */
    static final double GRAVITY=0.08,DRAG=0.98,AIR_FRICTION=0.91,GROUND_FRICTION=0.6*0.91;

    static final class Velocity {
        private final double x,y,z;
        Velocity(double x,double y,double z){this.x=x;this.y=y;this.z=z;}
        double x(){return x;}
        double y(){return y;}
        double z(){return z;}
        Velocity plus(Velocity o){return new Velocity(x+o.x,y+o.y,z+o.z);}
        /** As the client reads it: each axis within MAX_AXIS. */
        Velocity clamped(){return new Velocity(clamp(x),clamp(y),clamp(z));}
        private static double clamp(double v){return Math.max(-MAX_AXIS,Math.min(MAX_AXIS,v));}
    }
    static final Velocity ZERO=new Velocity(0,0,0);
    /** Whether no block stands on the straight line from this point to the explosion center. */
    @FunctionalInterface interface Sight { boolean clear(double x,double y,double z); }

    /** Vanilla exposure (Explosion.a(Vec3D, AxisAlignedBB)): the share of a grid of hitbox points that see the center. */
    static double seenPercent(double minX,double minY,double minZ,double maxX,double maxY,double maxZ,Sight sight) {
        double stepX=1/((maxX-minX)*2+1),stepY=1/((maxY-minY)*2+1),stepZ=1/((maxZ-minZ)*2+1);
        // Vanilla shifts the grid by an absolute offset rather than centering it: kept for identical results.
        double offsetX=(1-Math.floor(1/stepX)*stepX)/2,offsetZ=(1-Math.floor(1/stepZ)*stepZ)/2;
        int seen=0,total=0;
        for(double x=0;x<=1;x+=stepX)for(double y=0;y<=1;y+=stepY)for(double z=0;z<=1;z+=stepZ) {
            if(sight.clear(minX+x*(maxX-minX)+offsetX,minY+y*(maxY-minY),minZ+z*(maxZ-minZ)+offsetZ))seen++;
            total++;
        }
        return total==0?0:(double)seen/total;
    }

    /** Vanilla impact: 1 at the center, 0 at RANGE from the feet, times the exposure. */
    static double impact(double distance,double seen){return distance>RANGE?0:(1-distance/RANGE)*seen;}

    /** Explosion damage that Spigot 1.8.8 dealt a player in normal difficulty, after armor (4 % per point). */
    static double legacyDamage(double impact,double armorPoints) {
        int raw=(int)((impact*impact+impact)/2*8*RANGE+1);
        return raw*(25-Math.max(0,Math.min(20,armorPoints)))/25;
    }

    /** Vanilla push: from the explosion center toward the eyes, as strong as the impact, minus blast resistance. */
    static Velocity push(double dx,double dy,double dz,double impact,double resistance) {
        double length=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(length<1e-6)return ZERO;
        double strength=impact*(1-Math.max(0,Math.min(1,resistance)))/length;
        return new Velocity(dx*strength,dy*strength,dz*strength);
    }

    /**
     * TNTFuncraft jump: the look direction times the damage over the divisor, its vertical part replaced by a fixed
     * speed. The look keeps its pitch, so looking down sends the player up instead of far.
     */
    static Velocity jump(double lookX,double lookZ,double damage,double divisor,double vertical) {
        double speed=damage/divisor;
        return new Velocity(lookX*speed,vertical,lookZ*speed);
    }

    /** The motion a client keeps after moving (dx, dy, dz) during one tick: what an explosion push adds to. */
    static Velocity momentum(double dx,double dy,double dz,boolean onGround) {
        double friction=onGround?GROUND_FRICTION:AIR_FRICTION;
        return new Velocity(dx*friction,((onGround?0:dy)-GRAVITY)*DRAG,dz*friction);
    }

    /** A motion after some ticks in the air, as the client simulates it. */
    static Velocity glide(Velocity v,int ticks) {
        double x=v.x(),y=v.y(),z=v.z();
        for(int i=0;i<ticks;i++){x*=AIR_FRICTION;y=(y-GRAVITY)*DRAG;z*=AIR_FRICTION;}
        return new Velocity(x,y,z);
    }
}
