package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import java.util.*;

/** Map definition shared by games and the editor (mirror of orchestrator/maps.py). */
final class GameMap {
    static final List<String> SHOPS=Collections.unmodifiableList(Arrays.asList("blocs","armes","armures","equipement"));
    /** Resources of the single generator kind; diamonds only on a spawn island. */
    static final List<String> RESOURCES=Collections.unmodifiableList(Arrays.asList("bronze","fer","or","diamant"));
    static final List<String> NPC_SHOPS=Collections.unmodifiableList(Arrays.asList("blocs","armes","armures","equipement","tout"));
    /** "main": spawn island of a team. "island": any other island. "flank"/"rear": older maps, same as "island". */
    static final List<String> BED_TYPES=Collections.unmodifiableList(Arrays.asList("main","island","flank","rear"));
    /** An NPC or a generator belongs to the island of the nearest bed within this horizontal distance. */
    static final double ISLAND_RADIUS=24;
    /** Highest buildable block: bridge block Y + this, inclusive. */
    static final int BUILD_ABOVE_BRIDGE=9;
    /** No-build wall between neighbouring spawns: starts this far from the map centre (MDT mid: radius about 18)... */
    static final double SPAWN_WALL_START=22;
    /** ...and is twice this wide (MDT spawn islands stay about 27 blocks away from its axis). */
    static final double SPAWN_WALL_HALF_WIDTH=12;
    static final class Npc { double x,y,z,yaw; String shop; int side; }
    /** A generator is only a position: its island decides whether it drops diamonds and bed rewards. */
    static final class Gen { double x,y,z; }
    /** One bed = one island: a team's spawn island ("main") or a normal island (owner -1). */
    static final class Bed { String id,type,facing; int owner,x,y,z; double[] spawn;
        boolean main(){return type.equals("main");}
        BlockFace face(){return BlockFace.valueOf(facing.toUpperCase(Locale.ROOT));}
    }

    String name, layout;
    JsonArray modes; boolean enabled;
    final double[][] spawns=new double[2][];
    final List<Bed> beds=new ArrayList<>();
    final List<Npc> npcs=new ArrayList<>();
    final List<Gen> generators=new ArrayList<>();
    int minY, maxY, voidY; Integer bridgeY;
    double borderX, borderZ, borderSize;

    static GameMap parse(JsonObject o) {
        GameMap m=new GameMap();
        m.name=o.get("name").getAsString();
        m.layout=o.has("layout")&&!o.get("layout").isJsonNull()?o.get("layout").getAsString():null;
        m.modes=o.has("modes")?o.getAsJsonArray("modes"):new JsonArray();
        m.enabled=o.has("enabled")&&o.get("enabled").getAsBoolean();
        for(int i=0;i<2;i++) {
            JsonElement s=o.getAsJsonArray("spawns").get(i);
            if(!s.isJsonNull()){JsonArray a=s.getAsJsonArray();m.spawns[i]=new double[]{a.get(0).getAsDouble(),a.get(1).getAsDouble(),a.get(2).getAsDouble(),a.get(3).getAsDouble(),a.get(4).getAsDouble()};}
        }
        for(JsonElement e:o.getAsJsonArray("beds")) {
            JsonObject b=e.getAsJsonObject();Bed bed=new Bed();
            bed.id=b.get("id").getAsString();bed.type=b.get("type").getAsString();bed.owner=b.get("owner").getAsInt();
            bed.x=b.get("x").getAsInt();bed.y=b.get("y").getAsInt();bed.z=b.get("z").getAsInt();bed.facing=b.get("facing").getAsString();
            JsonArray a=b.getAsJsonArray("spawn");bed.spawn=new double[5];for(int k=0;k<5;k++)bed.spawn[k]=a.get(k).getAsDouble();
            m.beds.add(bed);
        }
        for(JsonElement e:o.getAsJsonArray("npcs")) {
            JsonObject n=e.getAsJsonObject();Npc npc=new Npc();
            npc.x=n.get("x").getAsDouble();npc.y=n.get("y").getAsDouble();npc.z=n.get("z").getAsDouble();npc.yaw=n.get("yaw").getAsDouble();
            npc.shop=n.get("shop").getAsString();npc.side=n.get("side").getAsInt();m.npcs.add(npc);
        }
        for(JsonElement e:o.getAsJsonArray("generators")) {
            JsonObject g=e.getAsJsonObject();Gen gen=new Gen();
            gen.x=g.get("x").getAsDouble();gen.y=g.get("y").getAsDouble();gen.z=g.get("z").getAsDouble();m.generators.add(gen);
        }
        JsonObject build=o.getAsJsonObject("build");m.minY=build.get("min_y").getAsInt();m.maxY=build.get("max_y").getAsInt();
        m.bridgeY=build.has("bridge_y")?build.get("bridge_y").getAsInt():null;
        if(m.bridgeY!=null)m.maxY=m.bridgeY+BUILD_ABOVE_BRIDGE;
        m.voidY=o.get("void_y").getAsInt();
        JsonObject border=o.getAsJsonObject("border");
        m.borderX=border.get("x").getAsDouble();m.borderZ=border.get("z").getAsDouble();m.borderSize=border.get("size").getAsDouble();
        return m;
    }

    private static JsonArray numbers(double[] values) {
        JsonArray a=new JsonArray();
        for(double v:values)a.add(new JsonPrimitive(v));
        return a;
    }

    JsonObject toJson() {
        JsonObject o=new JsonObject();
        o.addProperty("name",name);o.add("modes",modes);o.addProperty("enabled",enabled);
        JsonArray spawnArray=new JsonArray(),bedArray=new JsonArray();
        for(int i=0;i<2;i++)spawnArray.add(spawns[i]==null?JsonNull.INSTANCE:numbers(spawns[i]));
        for(Bed b:beds) {
            JsonObject j=new JsonObject();j.addProperty("id",b.id);j.addProperty("type",b.type);j.addProperty("owner",b.owner);
            j.addProperty("x",b.x);j.addProperty("y",b.y);j.addProperty("z",b.z);j.addProperty("facing",b.facing);
            j.add("spawn",numbers(b.spawn));bedArray.add(j);
        }
        o.add("spawns",spawnArray);o.add("beds",bedArray);
        JsonArray npcArray=new JsonArray();
        for(Npc n:npcs){JsonObject j=new JsonObject();j.addProperty("x",n.x);j.addProperty("y",n.y);j.addProperty("z",n.z);j.addProperty("yaw",n.yaw);j.addProperty("shop",n.shop);j.addProperty("side",n.side);npcArray.add(j);}
        o.add("npcs",npcArray);
        JsonArray genArray=new JsonArray();
        for(Gen g:generators){JsonObject j=new JsonObject();j.addProperty("x",g.x);j.addProperty("y",g.y);j.addProperty("z",g.z);j.addProperty("type","tout");genArray.add(j);}
        o.add("generators",genArray);
        JsonObject build=new JsonObject();build.addProperty("min_y",minY);build.addProperty("max_y",maxY);if(bridgeY!=null)build.addProperty("bridge_y",bridgeY);o.add("build",build);
        o.addProperty("void_y",voidY);
        JsonObject border=new JsonObject();border.addProperty("x",borderX);border.addProperty("z",borderZ);border.addProperty("size",borderSize);o.add("border",border);
        return o;
    }

    Location spawn(World w,int side) {
        double[] s=spawns[side];
        return s==null?new Location(w,0.5,65,0.5):new Location(w,s[0],s[1],s[2],(float)s[3],(float)s[4]);
    }
    static Location location(World w,double[] s){return new Location(w,s[0],s[1],s[2],(float)s[3],(float)s[4]);}
    Block foot(World w,Bed bed){return w.getBlockAt(bed.x,bed.y,bed.z);}

    /** Map bed whose foot or head is this block position (the block itself may already be gone). */
    Bed bedAt(Block block) {
        for(Bed bed:beds){Block foot=foot(block.getWorld(),bed);if(foot.equals(block)||foot.getRelative(bed.face()).equals(block))return bed;}
        return null;
    }
    /** Map bed of a bed block currently in the world, found through its own foot. */
    @SuppressWarnings("deprecation")
    Bed bedOf(Block block) {
        if(block.getType()!=Material.BED_BLOCK)return null;
        byte data=block.getData();
        Block foot=(data&8)==0?block:block.getRelative(Layout.bedFacing(data).getOppositeFace());
        for(Bed bed:beds)if(foot.getX()==bed.x&&foot.getY()==bed.y&&foot.getZ()==bed.z)return bed;
        return null;
    }
    /** Island of a position: nearest bed within ISLAND_RADIUS (horizontal), or null (mid, bridges). */
    Bed islandOf(double x,double z) {
        Bed best=null;double bestDistance=ISLAND_RADIUS*ISLAND_RADIUS;
        for(Bed bed:beds){double dx=x-(bed.x+0.5),dz=z-(bed.z+0.5),d=dx*dx+dz*dz;if(d<=bestDistance){best=bed;bestDistance=d;}}
        return best;
    }
    /** True if a block at this horizontal position would let the two spawn islands be bridged without the mid. */
    boolean betweenSpawns(double x,double z) {
        Bed[] main=new Bed[2];
        for(Bed bed:beds)if(bed.main()&&bed.owner>=0&&bed.owner<2)main[bed.owner]=bed;
        if(main[0]==null||main[1]==null)return false;
        return RushRules.betweenSpawns(x,z,borderX,borderZ,main[0].x+0.5,main[0].z+0.5,main[1].x+0.5,main[1].z+0.5,
            SPAWN_WALL_START,SPAWN_WALL_HALF_WIDTH);
    }
    /** Team whose spawn island holds this generator, or -1. */
    int spawnTeam(Gen gen) {
        Bed island=islandOf(gen.x,gen.z);
        return island!=null&&island.main()?island.owner:-1;
    }
    /** Resources dropped by a generator: bronze, iron and gold, plus diamonds on a spawn island. */
    List<String> resources(Gen gen) {
        return spawnTeam(gen)>=0?RESOURCES:RESOURCES.subList(0,3);
    }
    static String bedLabel(Bed bed) {
        if(bed.main())return "Spawn "+(bed.owner==0?"orange":"rose");
        return bed.id.matches("ile_\\d+")?"Île "+bed.id.substring(4):"Île ("+bed.id+")";
    }
    static String shopLabel(String shop) {
        switch(shop){case "blocs":return "Le Bâtisseur";case "armes":return "Le Terroriste";case "armures":return "L’Armurier";case "tout":return "Marchand";default:return "Le Tavernier";}
    }
    /** Bronze is the brick item (CLAY_BRICK in 1.9; BRICK is the block there). */
    static Material generatorItem(String type) {
        switch(type){case "bronze":return Material.CLAY_BRICK;case "fer":return Material.IRON_INGOT;case "diamant":return Material.DIAMOND;default:return Material.GOLD_INGOT;}
    }
}
