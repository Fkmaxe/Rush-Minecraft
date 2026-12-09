package fr.rush.paper;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Bed;

/** Built-in layouts for maps that have no saved world yet. */
final class Layout {
    private Layout() {}

    static void generate(World world,GameMap map) {
        if("classic".equals(map.layout))classic(world,map);
        else if("empty".equals(map.layout))
            for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)world.getBlockAt(x,63,z).setType(Material.GLASS,false);
    }

    private static void classic(World world,GameMap map) {
        for(int side=0;side<2;side++) {
            int x=side==0?-32:32;
            for(int dx=-7;dx<=7;dx++)for(int z=-7;z<=7;z++) {
                world.getBlockAt(x+dx,63,z).setType(Material.BEDROCK,false);
                world.getBlockAt(x+dx,64,z).setType(side==0?Material.ORANGE_TERRACOTTA:Material.PINK_TERRACOTTA,false);
            }
        }
        for(int x=-4;x<=4;x++)for(int z=-4;z<=4;z++)world.getBlockAt(x,64,z).setType(Material.SANDSTONE,false);
        for(GameMap.Bed bed:map.beds)placeBed(map.foot(world,bed),bed.face(),bed.owner);
    }

    /** Bed in its owner's color: orange, pink or white for a neutral island. */
    static void placeBed(Block foot,BlockFace facing,int owner) {
        Material type=owner==0?Material.ORANGE_BED:owner==1?Material.PINK_BED:Material.WHITE_BED;
        for(Bed.Part part:Bed.Part.values()) {
            Block block=part==Bed.Part.FOOT?foot:foot.getRelative(facing);
            Bed data=(Bed)Bukkit.createBlockData(type);data.setFacing(facing);data.setPart(part);block.setBlockData(data,false);
        }
    }
}
