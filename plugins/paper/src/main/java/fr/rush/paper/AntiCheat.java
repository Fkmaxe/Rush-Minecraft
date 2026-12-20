package fr.rush.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.v1_9_R2.AxisAlignedBB;
import net.minecraft.server.v1_9_R2.Chunk;
import net.minecraft.server.v1_9_R2.EntityPlayer;
import net.minecraft.server.v1_9_R2.MinecraftServer;
import net.minecraft.server.v1_9_R2.WorldServer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.v1_9_R2.CraftWorld;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftPlayer;
import org.bukkit.craftbukkit.v1_9_R2.util.CraftMagicNumbers;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.util.Vector;
import java.util.*;

/**
 * Rush anti-cheat. Refuses, silently, what no client can do: placing, breaking or lighting a block out of reach,
 * through a wall or on a face its player cannot see. Measures the rest (knockback taken in the air, hit reach, swings,
 * clicks per second, aim when placing, flight) and alerts the staff when a player's numbers leave no doubt; nothing is
 * sanctioned automatically. Its cost stays out of sight: one task a tick records each player's position, and the
 * raytraces only run on a click, one or two rays for a legit one.
 */
final class AntiCheat implements Listener {
    /** Positions kept per player, one per tick: two seconds. */
    private static final int HISTORY=40;
    /**
     * The work one player's checks may cost, counted in cells looked at: a bucket of 40 000 refilled by 2 000 a tick. A
     * legit click costs a few dozen, so the clicks of a whole second of lag, handled at once, still fit; a refused one
     * a few thousand (under 8 000 in a test world 30 % solid), so spamming them costs the server about 0.1 ms a tick
     * once it is empty.
     */
    private static final double WORK=40000,REFILL=2000,BASE=50;
    /** A block changed this recently may still differ on a client: it never blocks a line of sight. */
    private static final int RECENT=40;
    /** An eye this little behind a face still counts as in front of it: positions travel with 0.03 of slack. */
    private static final double FACE_SLACK=0.1;
    /** Two alerts about the same player and check are at least this far apart (ticks). */
    private static final int ALERT_TICKS=1200;
    private static final int NONE=Integer.MIN_VALUE;
    private static final Map<String,String> REASONS=new HashMap<>();
    static {
        REASONS.put("reach","hors de portée");REASONS.put("wall","à travers un mur");
        REASONS.put("face","sur une face cachée");REASONS.put("burst","en rafale");
    }

    /** A knockback being watched: the hit, when to judge it, its direction and speed. */
    private static final class Knock {
        final int tick,end;final double ux,uz,speed;final boolean air;
        Knock(int tick,int end,double ux,double uz,double speed,boolean air){this.tick=tick;this.end=end;this.ux=ux;this.uz=uz;this.speed=speed;this.air=air;}
    }
    /** A placement whose aim is judged once the look that went with the click has arrived. */
    private static final class Aim {
        final int tick,x,y,z,face;final double[] eyes;final float yaw,pitch;
        Aim(int tick,int x,int y,int z,int face,double[] eyes,float yaw,float pitch){this.tick=tick;this.x=x;this.y=y;this.z=z;this.face=face;this.eyes=eyes;this.yaw=yaw;this.pitch=pitch;}
    }
    /** What the anti-cheat knows of one player during this game. */
    private static final class Watch {
        final double[] x=new double[HISTORY],y=new double[HISTORY],z=new double[HISTORY];
        final int[] tick=new int[HISTORY];
        int head=-1,size;
        final ArrayDeque<Integer> refusals=new ArrayDeque<>();
        final Map<String,Integer> reasons=new TreeMap<>();
        int refused,logged,logSecond=NONE,workTick=NONE;
        double work,lastReach=Double.NaN;long looked;
        Knock knock;
        final CheatRules.Window airKnocks=new CheatRules.Window(10);
        int airSamples,airLow,groundSamples;double airSum,airMin=Double.POSITIVE_INFINITY,groundSum;
        final CheatRules.Window far=new CheatRules.Window(15),noSwing=new CheatRules.Window(15);
        int hits,farHits,noSwings,swingTick=NONE,pendingHit=NONE;double reachMax;
        final CheatRules.Clicks clicks=new CheatRules.Clicks();
        int cpsMax,cpsHigh;
        final List<Aim> aims=new ArrayList<>(4);
        final CheatRules.Window missed=new CheatRules.Window(20);
        int aimSamples,aimMisses;
        int air,airMoves,moves,flights,velocityTick=NONE/2,teleportTick=NONE/2;
        final Map<String,Integer> alerted=new HashMap<>();
        void record(int now,double px,double py,double pz){head=(head+1)%HISTORY;x[head]=px;y[head]=py;z[head]=pz;tick[head]=now;if(size<HISTORY)size++;}
        /** Index of the k-th newest position, 0 being the newest. */
        int at(int k){return Math.floorMod(head-k,HISTORY);}
        boolean active(){return refused+hits+airSamples+groundSamples+aimSamples+cpsMax+flights>0;}
    }

    private final RushPlugin plugin;
    private final Arena arena;
    private final boolean enabled,alerts;
    private final double blockReach,hitReach,knockbackShare;
    private final int cpsAlert;
    /** Blocks that stop a line of sight: Bukkit's occluding materials, full cubes in every client version. */
    private final Set<net.minecraft.server.v1_9_R2.Block> opaque=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Long,Integer> changed=new HashMap<>();
    private final Map<UUID,Watch> watches=new HashMap<>();
    private long nanos,maxNanos,calls;
    private boolean summarized;

    AntiCheat(RushPlugin plugin,Arena arena) {
        this.plugin=plugin;this.arena=arena;
        JsonElement raw=plugin.config.get("anticheat");
        JsonObject settings=raw!=null&&raw.isJsonObject()?raw.getAsJsonObject():new JsonObject();
        enabled=!settings.has("enabled")||settings.get("enabled").getAsBoolean();
        alerts=!settings.has("alerts")||settings.get("alerts").getAsBoolean();
        blockReach=number(settings,"block_reach",5.0);
        hitReach=number(settings,"hit_reach",3.3);
        knockbackShare=number(settings,"knockback_share",0.6);
        cpsAlert=(int)number(settings,"cps_alert",30);
        for(Material m:Material.values())if(m.isBlock()&&m.isOccluding()&&m!=Material.AIR) {
            net.minecraft.server.v1_9_R2.Block block=CraftMagicNumbers.getBlock(m);
            if(block!=null&&CraftMagicNumbers.getMaterial(block)==m)opaque.add(block);
        }
    }
    private static double number(JsonObject settings,String key,double fallback){return settings.has(key)?settings.get(key).getAsDouble():fallback;}
    void start() {
        if(!enabled)return;
        Bukkit.getScheduler().runTaskTimer(plugin,this::tick,1,1);
        plugin.event("anticheat_ready",RushPlugin.fields("block_reach",blockReach,"hit_reach",hitReach,"knockback_share",knockbackShare,"cps_alert",cpsAlert,"alerts",alerts,"opaque_blocks",opaque.size()),false);
    }
    private static int now(){return MinecraftServer.currentTick;}
    private Watch watch(Player p){return watches.computeIfAbsent(p.getUniqueId(),id->new Watch());}
    private void cost(long spent){nanos+=spent;calls++;if(spent>maxNanos)maxNanos=spent;}

    // ------------------------------------------------------------------ step 1: impossible clicks are refused
    /** A block placed against another: true if allowed. Also queues the check of the aim that went with it. */
    boolean place(Player p,Block against,Block placed) {
        int face=face(against.getFace(placed));
        boolean allowed=check(p,"place",against,face,placed);
        if(allowed&&enabled&&face>=0&&p.getGameMode()==GameMode.SURVIVAL) {
            Watch w=watch(p);EntityPlayer h=((CraftPlayer)p).getHandle();
            if(w.aims.size()<8)w.aims.add(new Aim(now(),against.getX(),against.getY(),against.getZ(),face,eyes(p,w),h.yaw,h.pitch));
        }
        return allowed;
    }
    /** A block broken: true if allowed. */
    boolean dig(Player p,Block b){return check(p,"break",b,-1,null);}
    /** A TNT lit with a click: true if allowed. */
    boolean ignite(Player p,Block tnt,BlockFace face){return check(p,"ignite",tnt,face(face),null);}
    /** The distance from the player's eyes to the last block he clicked, for the logs. */
    Object lastReach(Player p){Watch w=watches.get(p.getUniqueId());return w==null?null:num(w.lastReach);}

    private static int face(BlockFace face) {
        if(face==null)return -1;
        switch(face) {
            case DOWN: return CheatRules.DOWN;
            case UP: return CheatRules.UP;
            case NORTH: return CheatRules.NORTH;
            case SOUTH: return CheatRules.SOUTH;
            case WEST: return CheatRules.WEST;
            case EAST: return CheatRules.EAST;
            default: return -1;
        }
    }
    /**
     * Whether a client could have clicked the target: one of its possible eyes within reach and, when it clicked a
     * face of a plain full cube, in front of that face and seeing it; otherwise seeing any face of the block.
     */
    private boolean check(Player p,String action,Block target,int face,Block skip) {
        if(!enabled||p.getGameMode()!=GameMode.SURVIVAL)return true;
        long started=System.nanoTime();
        try {
            Watch w=watch(p);int now=now();
            w.work=w.workTick==NONE?WORK:Math.min(WORK,w.work+(now-w.workTick)*REFILL);w.workTick=now;
            if(w.work<=0)return refuse(p,w,action,"burst",target,Double.NaN);
            int[] looked={0};
            String reason=judge(p,w,now,target,face,skip,looked);
            w.work-=BASE+looked[0];w.looked+=looked[0];
            return reason==null||refuse(p,w,action,reason,target,w.lastReach);
        } finally {cost(System.nanoTime()-started);}
    }
    /** Why no client could have clicked the target ("reach", "face" or "wall"), or null when one could. */
    private String judge(Player p,Watch w,int now,Block target,int face,Block skip,int[] looked) {
        int x=target.getX(),y=target.getY(),z=target.getZ();
        double[] eyes=eyes(p,w);
        double reach=Double.POSITIVE_INFINITY;
        for(int i=0;i<eyes.length;i+=3)reach=Math.min(reach,CheatRules.distance(eyes[i],eyes[i+1],eyes[i+2],x,y,z));
        w.lastReach=reach;
        if(reach>blockReach)return "reach";
        int sx=skip==null?NONE:skip.getX(),sy=skip==null?NONE:skip.getY(),sz=skip==null?NONE:skip.getZ();
        // A replaceable block (air the client saw as a block, grass) is placed into: no face to hold to.
        boolean strict=face>=0&&skip!=null&&!(sx==x&&sy==y&&sz==z)&&target.getType().isOccluding();
        if(strict) {
            boolean facing=false;
            for(int i=0;i<eyes.length&&!facing;i+=3)facing=CheatRules.front(eyes[i],eyes[i+1],eyes[i+2],x,y,z,face)>-FACE_SLACK;
            if(!facing)return "face";
        }
        CheatRules.Solid solid=solid(now,looked);
        // First the center of each face from each eye (a legit click stops there), then the whole faces.
        for(int pass=0;pass<2;pass++)for(int i=0;i<eyes.length;i+=3) {
            double ex=eyes[i],ey=eyes[i+1],ez=eyes[i+2];
            if(CheatRules.distance(ex,ey,ez,x,y,z)>blockReach)continue;
            if(strict) {
                if(CheatRules.front(ex,ey,ez,x,y,z,face)<=-FACE_SLACK)continue;
                double[] e=CheatRules.before(ex,ey,ez,x,y,z,face,0.002);
                if(CheatRules.sees(e[0],e[1],e[2],x,y,z,face,sx,sy,sz,solid,pass==1))return null;
            } else if(CheatRules.seesCell(ex,ey,ez,x,y,z,sx,sy,sz,solid,pass==1))return null;
        }
        return "wall";
    }
    /**
     * Where the player's eyes may have been when he clicked: his position now and over the last ticks (a client picks
     * its target before sending its move, newer ones from a position between two ticks), at each eye height.
     */
    private static double[] eyes(Player p,Watch w) {
        EntityPlayer h=((CraftPlayer)p).getHandle();
        double[] spots=new double[15];
        int n=spot(spots,0,h.locX,h.locY,h.locZ);
        for(int k=0;k<3&&k<w.size;k++){int i=w.at(k);n=spot(spots,n,w.x[i],w.y[i],w.z[i]);}
        if(w.size>0){int i=w.at(0);n=spot(spots,n,(h.locX+w.x[i])/2,(h.locY+w.y[i])/2,(h.locZ+w.z[i])/2);}
        double[] heights=h.inWater?CheatRules.EYES_IN_WATER:CheatRules.EYES;
        double[] eyes=new double[n*heights.length];
        int m=0;
        for(int s=0;s<n;s+=3)for(double eye:heights){eyes[m++]=spots[s];eyes[m++]=spots[s+1]+eye;eyes[m++]=spots[s+2];}
        return eyes;
    }
    private static int spot(double[] spots,int n,double x,double y,double z) {
        for(int i=0;i<n;i+=3)if(Math.abs(spots[i]-x)<0.01&&Math.abs(spots[i+1]-y)<0.01&&Math.abs(spots[i+2]-z)<0.01)return n;
        spots[n]=x;spots[n+1]=y;spots[n+2]=z;
        return n+3;
    }
    /**
     * Opaque full cubes that did not change lately; unloaded chunks never stop a line (and are never loaded). Counts
     * the cells looked at, the work of the check.
     */
    private CheatRules.Solid solid(int now,int[] looked) {
        WorldServer world=((CraftWorld)plugin.world).getHandle();
        Chunk[] last={null};
        return (x,y,z)->{
            looked[0]++;
            if(y<0||y>255)return false;
            Chunk chunk=last[0];
            if(chunk==null||chunk.locX!=x>>4||chunk.locZ!=z>>4){chunk=world.getChunkIfLoaded(x>>4,z>>4);if(chunk==null)return false;last[0]=chunk;}
            if(!opaque.contains(chunk.a(x,y,z).getBlock()))return false;
            Integer at=changed.get(cell(x,y,z));
            return at==null||now-at>RECENT;
        };
    }
    private static long cell(int x,int y,int z){return ((long)x&0x3FFFFFFL)<<38|((long)z&0x3FFFFFFL)<<12|((long)y&0xFFFL);}
    /** A block that just changed, which clients may not show yet: it stops no line of sight for a while. */
    void changed(Block b){changed.put(cell(b.getX(),b.getY(),b.getZ()),now());}
    private boolean refuse(Player p,Watch w,String action,String reason,Block target,double reach) {
        int now=now();
        w.refused++;w.reasons.merge(reason,1,Integer::sum);
        w.refusals.addLast(now);
        while(now-w.refusals.peekFirst()>600||w.refusals.size()>100)w.refusals.removeFirst();
        if(w.logSecond!=now/20){w.logSecond=now/20;w.logged=0;}
        if(w.logged++<5)plugin.event("cheat_refused",RushPlugin.fields("player",p.getUniqueId().toString(),"action",action,"reason",reason,
            "block",target.getX()+":"+target.getY()+":"+target.getZ(),"reach",num(reach),"ping",RushPlugin.ping(p),"training",arena.training()),false);
        if(w.refusals.size()>=3)alert(p,"blocks",w.refusals.size()+" poses ou casses refusées en 30 s ("+reasons(w.reasons)+")");
        return false;
    }
    private static String reasons(Map<String,Integer> counts) {
        StringJoiner out=new StringJoiner(", ");
        for(Map.Entry<String,Integer> entry:counts.entrySet())out.add(REASONS.getOrDefault(entry.getKey(),entry.getKey())+" : "+entry.getValue());
        return out.toString();
    }

    // ------------------------------------------------------------------ step 2: measures and alerts
    /** A hit accepted by the game: returns how far it reached, from the attacker's eyes to the victim's hitbox. */
    double hit(Player attacker,Player victim) {
        if(!enabled)return Double.NaN;
        long started=System.nanoTime();
        try {
            Watch a=watch(attacker),v=watch(victim);int now=now();
            double[] eyes=eyes(attacker,a);
            EntityPlayer target=((CraftPlayer)victim).getHandle();
            // The attacker saw the victim where the server had him a round trip and an interpolation ago.
            int window=Math.min(20,4+(RushPlugin.ping(attacker)+49)/50);
            double reach=body(eyes,target.locX,target.locY,target.locZ),px=target.locX,py=target.locY,pz=target.locZ;
            for(int k=0;k<v.size;k++) {
                int i=v.at(k);
                if(now-v.tick[i]>window)break;
                reach=Math.min(reach,Math.min(body(eyes,v.x[i],v.y[i],v.z[i]),body(eyes,(v.x[i]+px)/2,(v.y[i]+py)/2,(v.z[i]+pz)/2)));
                px=v.x[i];py=v.y[i];pz=v.z[i];
            }
            boolean far=reach>hitReach;
            a.hits++;if(far)a.farHits++;
            a.reachMax=Math.max(a.reachMax,reach);a.far.add(far);
            if(a.far.flagged()>=3)alert(attacker,"reach",a.far.flagged()+" coups sur les "+a.far.size()+" derniers portés au-delà de "+hitReach+" blocs (max "+String.format(Locale.ROOT,"%.2f",a.reachMax)+")");
            // 1.9+ clients send their swing right after the attack.
            if(a.swingTick==now)a.noSwing.add(false);else a.pendingHit=now;
            return reach;
        } finally {cost(System.nanoTime()-started);}
    }
    private static double body(double[] eyes,double x,double y,double z) {
        double best=Double.POSITIVE_INFINITY;
        for(int i=0;i<eyes.length;i+=3)best=Math.min(best,CheatRules.toBody(eyes[i],eyes[i+1],eyes[i+2],x,y,z));
        return best;
    }
    /**
     * The knockback a hit sends: watched until the victim's moves must show it (his round trip, plus a margin). Only a
     * victim in the air can be judged: on the ground, holding forward or jumping legitimately absorbs most of it.
     */
    void knock(Player victim,Vector velocity) {
        if(!enabled||arena.training())return;
        Watch w=watch(victim);int now=now();
        w.knock=null;
        double speed=Math.hypot(velocity.getX(),velocity.getZ());
        if(speed<0.1)return;
        double ux=velocity.getX()/speed,uz=velocity.getZ()/speed;
        EntityPlayer h=((CraftPlayer)victim).getHandle();
        AxisAlignedBB box=h.getBoundingBox();
        // Against a wall the push stops at once, in a web, water or on a ladder it is slowed down: nothing to judge.
        if(!h.world.getCubes(h,new AxisAlignedBB(box.a,box.b+0.1,box.c,box.d,box.e-0.1,box.f).c(ux*0.6,0,uz*0.6)).isEmpty()||climbing(victim))return;
        // What the server sees, not the client's own word (a cheat claims to be on the ground).
        boolean air=h.world.getCubes(h,new AxisAlignedBB(box.a,box.b-0.5,box.c,box.d,box.b,box.f)).isEmpty();
        int echo=2+(RushPlugin.ping(victim)+49)/50;
        w.knock=new Knock(now,now+Math.min(40,echo+8),ux,uz,speed,air);
    }

    private void tick() {
        long started=System.nanoTime();
        int now=now();
        for(Player p:Bukkit.getOnlinePlayers()) {
            Watch w=watch(p);EntityPlayer h=((CraftPlayer)p).getHandle();
            w.record(now,h.locX,h.locY,h.locZ);
            if(!arena.playing(p)||p.isDead()){w.knock=null;w.aims.clear();w.pendingHit=NONE;w.air=0;w.cpsHigh=0;continue;}
            knockback(p,w,now);
            aims(p,w,h,now);
            swings(p,w,now);
            clicks(p,w,now);
            fly(p,w,h,now);
        }
        if(now%20==0)changed.values().removeIf(at->now-at>RECENT);
        cost(System.nanoTime()-started);
    }
    private void knockback(Player p,Watch w,int now) {
        Knock k=w.knock;
        if(k==null||now<k.end)return;
        w.knock=null;
        double[] xs=new double[HISTORY],ys=new double[HISTORY],zs=new double[HISTORY];
        int n=0;
        for(int j=w.size-1;j>=0;j--){int i=w.at(j);if(w.tick[i]>=k.tick&&w.tick[i]<=k.end){xs[n]=w.x[i];ys[n]=w.y[i];zs[n]=w.z[i];n++;}}
        boolean moved=false;
        for(int i=1;i<n&&!moved;i++)moved=Math.abs(xs[i]-xs[i-1])+Math.abs(ys[i]-ys[i-1])+Math.abs(zs[i]-zs[i-1])>1e-4;
        if(n<3||!moved)return; // No move sent at all: a lagging client, nothing to judge.
        double share=CheatRules.knockback(k.ux,k.uz,k.speed,xs,zs,n);
        if(Double.isNaN(share))return;
        // Judged only if the victim stayed clear of the ground (and of webs, water, ladders) the whole time: landing
        // then jumping against the push legitimately cancels most of it.
        boolean air=k.air;
        EntityPlayer h=((CraftPlayer)p).getHandle();
        for(int i=0;i<n&&air;i++)
            air=h.world.getCubes(h,new AxisAlignedBB(xs[i]-0.3,ys[i]-0.5,zs[i]-0.3,xs[i]+0.3,ys[i],zs[i]+0.3)).isEmpty()&&!slowed(p.getWorld(),xs[i],ys[i],zs[i]);
        plugin.event("knockback_judged",RushPlugin.fields("player",p.getUniqueId().toString(),"share",num(share),"air",air,"speed",num(k.speed),"positions",n),true);
        if(!air){w.groundSamples++;w.groundSum+=share;return;}
        boolean low=share<knockbackShare;
        w.airSamples++;w.airSum+=share;w.airMin=Math.min(w.airMin,share);if(low)w.airLow++;
        w.airKnocks.add(low);
        if(w.airKnocks.suspect(6,2.0/3))alert(p,"knockback",w.airKnocks.flagged()+" coups reçus en l’air sur les "+w.airKnocks.size()+" derniers avec moins de "
            +percent(knockbackShare)+" du recul (moyenne "+percent(w.airSum/w.airSamples)+")");
    }
    private void aims(Player p,Watch w,EntityPlayer h,int now) {
        for(Iterator<Aim> it=w.aims.iterator();it.hasNext();) {
            Aim a=it.next();
            boolean aimed=aimed(a,a.yaw,a.pitch)||aimed(a,h.yaw,h.pitch);
            if(!aimed&&now-a.tick<2)continue; // The look sent with the click may arrive a tick or two later.
            it.remove();
            w.aimSamples++;if(!aimed)w.aimMisses++;
            w.missed.add(!aimed);
            if(w.missed.suspect(10,0.4))alert(p,"aim",w.missed.flagged()+" blocs posés sur les "+w.missed.size()+" derniers sans viser la face (pont assisté ?)");
        }
    }
    private boolean aimed(Aim a,float yaw,float pitch) {
        double[] look=CheatRules.look(yaw,pitch);
        for(int i=0;i<a.eyes.length;i+=3)if(CheatRules.aims(a.eyes[i],a.eyes[i+1],a.eyes[i+2],look,a.x,a.y,a.z,a.face,blockReach+0.5))return true;
        return false;
    }
    private void swings(Player p,Watch w,int now) {
        if(w.pendingHit==NONE||now-w.pendingHit<=2)return;
        w.pendingHit=NONE;w.noSwings++;w.noSwing.add(true);
        if(w.noSwing.flagged()>=3)alert(p,"noswing",w.noSwing.flagged()+" coups sur les "+w.noSwing.size()+" derniers sans mouvement du bras");
    }
    private void clicks(Player p,Watch w,int now) {
        int cps=w.clicks.perSecond(now);
        w.cpsMax=Math.max(w.cpsMax,cps);
        if(cpsAlert<=0||cps<cpsAlert){w.cpsHigh=0;return;}
        if(++w.cpsHigh==40)alert(p,"cps",cps+" clics par seconde tenus plus de 2 s (seuil "+cpsAlert+")");
    }
    /**
     * Flight (the server allows it for the TNT jumps, so vanilla never checks it): two seconds in the air without
     * falling, while moving, with no blast, hit, teleport or ladder to explain it.
     */
    private void fly(Player p,Watch w,EntityPlayer h,int now) {
        if(p.getAllowFlight()||plugin.moderation.isFrozen(p)||now-w.velocityTick<60||now-w.teleportTick<20||w.size<2){w.air=0;return;}
        if(h.locY<w.y[w.at(1)]-0.001||supported(h)||climbing(p)){w.air=0;return;}
        if(w.air++==0)w.airMoves=w.moves;
        if(w.air>=40&&w.moves-w.airMoves>=10){w.air=0;w.flights++;alert(p,"fly","2 s en l’air sans tomber, sans saut TNT, coup reçu ni échelle");}
    }
    private static boolean supported(EntityPlayer h) {
        AxisAlignedBB box=h.getBoundingBox();
        return !h.world.getCubes(h,new AxisAlignedBB(box.a,box.b-0.1,box.c,box.d,box.b+0.01,box.f)).isEmpty();
    }
    private static boolean climbing(Player p) {
        Block feet=p.getLocation().getBlock();
        return special(feet)||special(feet.getRelative(BlockFace.UP))||special(feet.getRelative(BlockFace.DOWN));
    }
    /** A web, water or a ladder at the feet or the body of a player standing there. */
    private static boolean slowed(org.bukkit.World world,double x,double y,double z) {
        int bx=(int)Math.floor(x),by=(int)Math.floor(y),bz=(int)Math.floor(z);
        return special(world.getBlockAt(bx,by,bz))||special(world.getBlockAt(bx,by+1,bz));
    }
    private static boolean special(Block b) {
        switch(b.getType()) {
            case LADDER: case VINE: case WEB: case WATER: case STATIONARY_WATER: case LAVA: case STATIONARY_LAVA: return true;
            default: return false;
        }
    }

    private void alert(Player p,String check,String detail) {
        if(!alerts||arena.training())return;
        Watch w=watch(p);int now=now();
        Integer last=w.alerted.get(check);
        if(last!=null&&now-last<ALERT_TICKS)return;
        w.alerted.put(check,now);
        plugin.event("cheat_alert",RushPlugin.fields("player",p.getUniqueId().toString(),"check",check,"detail",detail),false);
        JsonObject body=new JsonObject();
        body.addProperty("instance",plugin.config.get("id").getAsString());body.addProperty("player",p.getUniqueId().toString());
        body.addProperty("check",check);body.addProperty("detail",detail);
        plugin.api.post("/cheat",body,result->{},error->plugin.getLogger().warning("Alerte anti-triche non transmise : "+error));
    }
    private static String percent(double share){return Math.round(share*100)+" %";}
    /** A number for the logs: rounded, null when unknown (the JSON logs refuse NaN). */
    private static Object num(double v){return Double.isFinite(v)?Math.round(v*1000)/1000.0:null;}

    /** End of the game: one line per player with his numbers (to tune the thresholds), and what the checks cost. */
    void summary() {
        if(!enabled||summarized)return;
        summarized=true;
        for(Map.Entry<UUID,Watch> entry:watches.entrySet()) {
            Watch w=entry.getValue();
            if(!w.active())continue;
            plugin.event("anticheat_summary",RushPlugin.fields("player",entry.getKey().toString(),"refused",w.refused,"reasons",w.reasons,
                "hits",w.hits,"reach_max",num(w.reachMax),"far_hits",w.farHits,"no_swing",w.noSwings,
                "knockback_air",w.airSamples,"knockback_air_low",w.airLow,"knockback_air_mean",num(w.airSamples>0?w.airSum/w.airSamples:Double.NaN),"knockback_air_min",num(w.airMin),
                "knockback_ground",w.groundSamples,"knockback_ground_mean",num(w.groundSamples>0?w.groundSum/w.groundSamples:Double.NaN),
                "cps_max",w.cpsMax,"aims",w.aimSamples,"aim_misses",w.aimMisses,"flights",w.flights,"cells",w.looked),false);
        }
        plugin.event("anticheat_cost",RushPlugin.fields("cpu_ms",num(nanos/1e6),"max_ms",num(maxNanos/1e6),"calls",calls),false);
    }

    // ------------------------------------------------------------------ what the checks listen to
    @EventHandler(priority=EventPriority.MONITOR) public void placed(BlockPlaceEvent e){changed(e.getBlock());}
    @EventHandler(priority=EventPriority.MONITOR) public void broken(BlockBreakEvent e){changed(e.getBlock());}
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void exploded(EntityExplodeEvent e){for(Block b:e.blockList())changed(b);}
    /** Sand or gravel landing, or any other block an entity changes. */
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void fell(EntityChangeBlockEvent e){changed(e.getBlock());}
    /** Any other push (a TNT, another hit) ends the knockback being watched; any push explains a flight. */
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void velocity(PlayerVelocityEvent e) {
        Watch w=watch(e.getPlayer());int now=now();
        w.velocityTick=now;
        if(w.knock!=null&&w.knock.tick!=now)w.knock=null;
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void teleport(PlayerTeleportEvent e){Watch w=watch(e.getPlayer());w.teleportTick=now();w.knock=null;w.air=0;}
    @EventHandler(priority=EventPriority.MONITOR) public void death(PlayerDeathEvent e){Watch w=watch(e.getEntity());w.knock=null;w.air=0;w.aims.clear();}
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void move(PlayerMoveEvent e){if(enabled)watch(e.getPlayer()).moves++;}
    @EventHandler public void quit(PlayerQuitEvent e) {
        Watch w=watches.get(e.getPlayer().getUniqueId());
        if(w!=null){w.knock=null;w.aims.clear();w.pendingHit=NONE;w.size=0;w.air=0;}
    }
    /** Every swing: the one that must follow a hit. */
    @EventHandler(priority=EventPriority.MONITOR) public void swing(PlayerAnimationEvent e) {
        if(!enabled)return;
        Watch w=watch(e.getPlayer());
        w.swingTick=now();
        if(w.pendingHit!=NONE){w.pendingHit=NONE;w.noSwing.add(false);}
    }
    /**
     * A swing that aims at no block (in the air or at a player): a click for the clicks per second. Digging is not one,
     * but the block dug may vanish on the client before the server breaks it.
     */
    @EventHandler(priority=EventPriority.MONITOR) public void click(PlayerInteractEvent e) {
        if(!enabled)return;
        if(e.getAction()==Action.LEFT_CLICK_AIR)watch(e.getPlayer()).clicks.add(now());
        else if(e.getAction()==Action.LEFT_CLICK_BLOCK&&e.getClickedBlock()!=null)changed(e.getClickedBlock());
    }
}
