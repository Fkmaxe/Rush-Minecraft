package fr.rush.paper;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionType;
import java.util.*;

/**
 * A 1.9 item kind: material plus data (color or variant; always 0 for tools and armor, whose data is
 * their wear). Configuration files keep modern names (CUT_SANDSTONE, BRICK, efficiency...), translated here.
 */
final class Mat {
    final Material type;
    final short data;

    Mat(Material type,int data){this.type=type;this.data=type.getMaxDurability()>0?0:(short)data;}
    static Mat of(ItemStack stack){return new Mat(stack.getType(),stack.getDurability());}
    ItemStack stack(int amount){return new ItemStack(type,amount,data);}
    boolean matches(ItemStack stack){return stack!=null&&stack.getType()==type&&(type.getMaxDurability()>0||stack.getDurability()==data);}
    @Override public boolean equals(Object o){return o instanceof Mat&&((Mat)o).type==type&&((Mat)o).data==data;}
    @Override public int hashCode(){return type.hashCode()*31+data;}
    @Override public String toString(){return data==0?type.name():type.name()+":"+data;}

    private static final Map<String,Mat> MODERN=new HashMap<>();
    private static void alias(String modern,Material type,int data){MODERN.put(modern,new Mat(type,data));}
    static {
        alias("CUT_SANDSTONE",Material.SANDSTONE,2);alias("SMOOTH_SANDSTONE",Material.SANDSTONE,2);alias("CHISELED_SANDSTONE",Material.SANDSTONE,1);
        alias("END_STONE",Material.ENDER_STONE,0);alias("BRICK",Material.CLAY_BRICK,0);alias("BRICKS",Material.BRICK,0);
        alias("TERRACOTTA",Material.HARD_CLAY,0);
        String[] colors={"WHITE","ORANGE","MAGENTA","LIGHT_BLUE","YELLOW","LIME","PINK","GRAY","LIGHT_GRAY","CYAN","PURPLE","BLUE","BROWN","GREEN","RED","BLACK"};
        for(int i=0;i<16;i++) {
            alias(colors[i]+"_TERRACOTTA",Material.STAINED_CLAY,i);alias(colors[i]+"_WOOL",Material.WOOL,i);
            alias(colors[i]+"_STAINED_GLASS",Material.STAINED_GLASS,i);alias(colors[i]+"_STAINED_GLASS_PANE",Material.STAINED_GLASS_PANE,i);
            alias(colors[i]+"_CARPET",Material.CARPET,i);alias(colors[i]+"_BED",Material.BED,0);
        }
        for(String tool:new String[]{"SWORD","PICKAXE","AXE","HOE"}){alias("WOODEN_"+tool,Material.valueOf("WOOD_"+tool),0);alias("GOLDEN_"+tool,Material.valueOf("GOLD_"+tool),0);}
        for(String metal:new String[]{"STONE","IRON","DIAMOND"})alias(metal+"_SHOVEL",Material.valueOf(metal+"_SPADE"),0);
        alias("WOODEN_SHOVEL",Material.WOOD_SPADE,0);alias("GOLDEN_SHOVEL",Material.GOLD_SPADE,0);
        for(String armor:new String[]{"HELMET","CHESTPLATE","LEGGINGS","BOOTS"})alias("GOLDEN_"+armor,Material.valueOf("GOLD_"+armor),0);
        alias("ENCHANTED_GOLDEN_APPLE",Material.GOLDEN_APPLE,1);alias("COBWEB",Material.WEB,0);alias("OAK_PLANKS",Material.WOOD,0);
        alias("OAK_LOG",Material.LOG,0);alias("SNOWBALL",Material.SNOW_BALL,0);alias("EXPERIENCE_BOTTLE",Material.EXP_BOTTLE,0);
        alias("FIRE_CHARGE",Material.FIREBALL,0);alias("ENDER_EYE",Material.EYE_OF_ENDER,0);alias("IRON_BARS",Material.IRON_FENCE,0);
        alias("OAK_FENCE",Material.FENCE,0);alias("LEAD",Material.LEASH,0);alias("WRITABLE_BOOK",Material.BOOK_AND_QUILL,0);
        alias("FILLED_MAP",Material.MAP,0);alias("MAP",Material.EMPTY_MAP,0);alias("OAK_SIGN",Material.SIGN,0);alias("OAK_DOOR",Material.WOOD_DOOR,0);
        alias("PLAYER_HEAD",Material.SKULL_ITEM,3);alias("SKELETON_SKULL",Material.SKULL_ITEM,0);alias("GUNPOWDER",Material.SULPHUR,0);
        alias("COOKED_PORKCHOP",Material.GRILLED_PORK,0);alias("MUSHROOM_STEW",Material.MUSHROOM_SOUP,0);alias("MELON_SLICE",Material.MELON,0);
        alias("STONE_BRICKS",Material.SMOOTH_BRICK,0);alias("NETHER_BRICKS",Material.NETHER_BRICK,0);
    }

    /** A configuration name (modern or 1.9), or IllegalArgumentException. */
    static Mat parse(String name) {
        String key=name.toUpperCase(Locale.ROOT).replace("MINECRAFT:","");
        Mat modern=MODERN.get(key);
        if(modern!=null)return modern;
        Material type=Material.matchMaterial(key);
        if(type==null||type==Material.AIR)throw new IllegalArgumentException("Matériau inconnu : "+name);
        return new Mat(type,0);
    }

    private static final Map<String,String> ENCHANTMENTS=new HashMap<>();
    static {
        String[][] pairs={{"efficiency","DIG_SPEED"},{"sharpness","DAMAGE_ALL"},{"smite","DAMAGE_UNDEAD"},{"bane_of_arthropods","DAMAGE_ARTHROPODS"},
            {"knockback","KNOCKBACK"},{"fire_aspect","FIRE_ASPECT"},{"looting","LOOT_BONUS_MOBS"},{"protection","PROTECTION_ENVIRONMENTAL"},
            {"fire_protection","PROTECTION_FIRE"},{"feather_falling","PROTECTION_FALL"},{"blast_protection","PROTECTION_EXPLOSIONS"},
            {"projectile_protection","PROTECTION_PROJECTILE"},{"respiration","OXYGEN"},{"aqua_affinity","WATER_WORKER"},{"thorns","THORNS"},
            {"depth_strider","DEPTH_STRIDER"},{"frost_walker","FROST_WALKER"},{"silk_touch","SILK_TOUCH"},{"unbreaking","DURABILITY"},
            {"fortune","LOOT_BONUS_BLOCKS"},{"power","ARROW_DAMAGE"},{"punch","ARROW_KNOCKBACK"},{"flame","ARROW_FIRE"},
            {"infinity","ARROW_INFINITE"},{"luck_of_the_sea","LUCK"},{"lure","LURE"},{"mending","MENDING"}};
        for(String[] pair:pairs)ENCHANTMENTS.put(pair[0],pair[1]);
    }
    /** Enchantment from its modern key (efficiency) or 1.9 name (DIG_SPEED), or null. */
    static Enchantment enchantment(String key) {
        String k=key.toLowerCase(Locale.ROOT).replace("minecraft:","");
        String name=ENCHANTMENTS.get(k);
        return Enchantment.getByName(name!=null?name:k.toUpperCase(Locale.ROOT));
    }

    /** Potion from a modern name (SWIFTNESS, LONG_SWIFTNESS, STRONG_HEALING...) or a 1.9 one. */
    static PotionData potion(String name) {
        String key=name.toUpperCase(Locale.ROOT).replace("MINECRAFT:","");
        boolean extended=key.startsWith("LONG_"),upgraded=key.startsWith("STRONG_");
        if(extended||upgraded)key=key.substring(key.indexOf('_')+1);
        switch(key){case "SWIFTNESS":key="SPEED";break;case "LEAPING":key="JUMP";break;case "HEALING":key="INSTANT_HEAL";break;
            case "HARMING":key="INSTANT_DAMAGE";break;case "REGENERATION":key="REGEN";break;default:break;}
        return new PotionData(PotionType.valueOf(key),extended,upgraded);
    }
}
