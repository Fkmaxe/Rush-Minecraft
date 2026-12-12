package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import java.util.*;

/** Map definition shared by games and the editor (mirror of orchestrator/maps.py). */
final class GameMap {
    static final List<String> SHOPS=List.of("blocs","armes","armures","equipement");
    /** Resources a generator can drop; "tout" drops all of them (diamond only on a spawn island). */
    static final List<String> RESOURCES=List.of("bronze","fer","or","diamant");
    static final List<String> GENERATORS=List.of("bronze","fer","or","diamant","tout");
    static final List<String> NPC_SHOPS=List.of("blocs","armes","armures","equipement","tout");
    /** "main": spawn island of a team. "island": any other island. "flank"/"rear": older maps, same as "island". */
    static final List<String> BED_TYPES=List.of("main","island","flank","rear");
    /** An NPC or a generator belongs to the island of the nearest bed within this horizontal distance. */
    static final double ISLAND_RADIUS=24;
    static final class Npc { double x,y,z,yaw; String shop; int side; }
    static final class Gen { double x,y,z,period; String type; int side=-1; }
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
            gen.x=g.get("x").getAsDouble();gen.y=g.get("y").getAsDouble();gen.z=g.get("z").getAsDouble();gen.type=g.get("type").getAsString();
            gen.side=g.has("side")?g.get("side").getAsInt():-1;
            gen.period=g.has("period")&&!g.get("period").isJsonNull()?g.get("period").getAsDouble():0;m.generators.add(gen);
        }
        JsonObject build=o.getAsJsonObject("build");m.minY=build.get("min_y").getAsInt();m.maxY=build.get("max_y").getAsInt();
        m.bridgeY=build.has("bridge_y")?build.get("bridge_y").getAsInt():null;
        if(m.bridgeY!=null)m.maxY=m.bridgeY+8;
        m.voidY=o.get("void_y").getAsInt();
        JsonObject border=o.getAsJsonObject("border");
        m.borderX=border.get("x").getAsDouble();m.borderZ=border.get("z").getAsDouble();m.borderSize=border.get("size").getAsDouble();
        return m;
    }

    JsonObject toJson() {
        JsonObject o=new JsonObject();
        o.addProperty("name",name);o.add("modes",modes);o.addProperty("enabled",enabled);
        JsonArray spawnArray=new JsonArray(),bedArray=new JsonArray();
        for(int i=0;i<2;i++)
            if(spawns[i]==null)spawnArray.add(JsonNull.INSTANCE);else{JsonArray a=new JsonArray();for(double v:spawns[i])a.add(v);spawnArray.add(a);}
        for(Bed b:beds) {
            JsonObject j=new JsonObject();j.addProperty("id",b.id);j.addProperty("type",b.type);j.addProperty("owner",b.owner);
            j.addProperty("x",b.x);j.addProperty("y",b.y);j.addProperty("z",b.z);j.addProperty("facing",b.facing);
            JsonArray a=new JsonArray();for(double v:b.spawn)a.add(v);j.add("spawn",a);bedArray.add(j);
        }
        o.add("spawns",spawnArray);o.add("beds",bedArray);
        JsonArray npcArray=new JsonArray();
        for(Npc n:npcs){JsonObject j=new JsonObject();j.addProperty("x",n.x);j.addProperty("y",n.y);j.addProperty("z",n.z);j.addProperty("yaw",n.yaw);j.addProperty("shop",n.shop);j.addProperty("side",n.side);npcArray.add(j);}
        o.add("npcs",npcArray);
        JsonArray genArray=new JsonArray();
        for(Gen g:generators){JsonObject j=new JsonObject();j.addProperty("x",g.x);j.addProperty("y",g.y);j.addProperty("z",g.z);j.addProperty("type",g.type);j.addProperty("side",g.side);if(g.period>0)j.addProperty("period",g.period);genArray.add(j);}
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
    Bed bedOf(Block block) {
        if(!(block.getBlockData() instanceof org.bukkit.block.data.type.Bed data))return null;
        Block foot=data.getPart()==org.bukkit.block.data.type.Bed.Part.FOOT?block:block.getRelative(data.getFacing().getOppositeFace());
        for(Bed bed:beds)if(foot.getX()==bed.x&&foot.getY()==bed.y&&foot.getZ()==bed.z)return bed;
        return null;
    }
    /** Island of a position: nearest bed within ISLAND_RADIUS (horizontal), or null (mid, bridges). */
    Bed islandOf(double x,double z) {
        Bed best=null;double bestDistance=ISLAND_RADIUS*ISLAND_RADIUS;
        for(Bed bed:beds){double dx=x-(bed.x+0.5),dz=z-(bed.z+0.5),d=dx*dx+dz*dz;if(d<=bestDistance){best=bed;bestDistance=d;}}
        return best;
    }
    /** Team whose spawn island holds this generator, or -1. Older maps may still set the team explicitly. */
    int spawnTeam(Gen gen) {
        if(gen.side>=0)return gen.side;
        Bed island=islandOf(gen.x,gen.z);
        return island!=null&&island.main()?island.owner:-1;
    }
    /** Resources dropped by a generator: its own type, or every resource for "tout". */
    List<String> resources(Gen gen) {
        if(!gen.type.equals("tout"))return List.of(gen.type);
        return spawnTeam(gen)>=0?RESOURCES:RESOURCES.subList(0,3);
    }
    static String bedLabel(Bed bed) {
        return (bed.main()?"Spawn "+(bed.owner==0?"orange":"rose"):"Île")+" ("+bed.id+")";
    }
    static String shopLabel(String shop) {
        return switch(shop){case "blocs"->"Le Bâtisseur";case "armes"->"Le Terroriste";case "armures"->"L’Armurier";case "tout"->"Marchand";default->"Le Tavernier";};
    }
    static String generatorLabel(String type) { return switch(type){case "bronze"->"Bronze";case "fer"->"Fer";case "diamant"->"Diamant";case "tout"->"Toutes ressources";default->"Or";}; }
    static Material generatorItem(String type) { return switch(type){case "bronze"->Material.BRICK;case "fer"->Material.IRON_INGOT;case "diamant"->Material.DIAMOND;default->Material.GOLD_INGOT;}; }
}
