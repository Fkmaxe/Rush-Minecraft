package fr.rush.paper;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/** Built-in layouts for maps that have no saved world yet. */
final class Layout {
    private Layout() {}

    static void generate(World world,GameMap map) {
        if("classic".equals(map.layout))classic(world,map);
        else if("empty".equals(map.layout))
            for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)world.getBlockAt(x,63,z).setType(Material.GLASS,false);
    }

    @SuppressWarnings("deprecation")
    private static void classic(World world,GameMap map) {
        for(int side=0;side<2;side++) {
            int x=side==0?-32:32;
            for(int dx=-7;dx<=7;dx++)for(int z=-7;z<=7;z++) {
                world.getBlockAt(x+dx,63,z).setType(Material.BEDROCK,false);
                // Stained clay: orange 1, pink 6.
                world.getBlockAt(x+dx,64,z).setTypeIdAndData(Material.STAINED_CLAY.getId(),(byte)(side==0?1:6),false);
            }
        }
        for(int x=-4;x<=4;x++)for(int z=-4;z<=4;z++)world.getBlockAt(x,64,z).setType(Material.SANDSTONE,false);
        for(GameMap.Bed bed:map.beds)placeBed(map.foot(world,bed),bed.face());
    }

    /** Block data of a bed half: facing south 0, west 1, north 2, east 3; head bit 8. */
    static byte bedData(BlockFace facing,boolean head) {
        int data=facing==BlockFace.WEST?1:facing==BlockFace.NORTH?2:facing==BlockFace.EAST?3:0;
        return (byte)(head?data|8:data);
    }

    /** Facing of a bed half from its block data. */
    static BlockFace bedFacing(byte data) {
        switch(data&3) { case 1: return BlockFace.WEST; case 2: return BlockFace.NORTH; case 3: return BlockFace.EAST; default: return BlockFace.SOUTH; }
    }

    /** A bed (1.9 beds are all red), head on the facing side of the foot. */
    @SuppressWarnings("deprecation")
    static void placeBed(Block foot,BlockFace facing) {
        foot.setTypeIdAndData(Material.BED_BLOCK.getId(),bedData(facing,false),false);
        foot.getRelative(facing).setTypeIdAndData(Material.BED_BLOCK.getId(),bedData(facing,true),false);
    }
}
