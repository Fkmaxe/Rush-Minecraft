package fr.rush.paper;

import com.google.gson.*;
import net.minecraft.server.v1_9_R2.EntityVillager;
import net.minecraft.server.v1_9_R2.NBTTagCompound;
import org.bukkit.*;
import org.bukkit.craftbukkit.v1_9_R2.CraftWorld;
import org.bukkit.craftbukkit.v1_9_R2.inventory.CraftItemStack;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Configurable recipes, tagged starter equipment and native, multi-currency trades. */
final class RushItems implements Listener {
    static final class Offer {
        final String id,category,label; final Mat material; final int amount; final JsonObject definition;
        Offer(String id,String category,Mat material,int amount,String label,JsonObject definition){
            this.id=id;this.category=category;this.material=material;this.amount=amount;this.label=label;this.definition=definition;
        }
        String id(){return id;}
        String category(){return category;}
        Map<Mat,Integer> cost(String mode) {
            JsonObject cost=definition.getAsJsonObject("cost");
            if(definition.has("mode_cost")&&definition.getAsJsonObject("mode_cost").has(mode))cost=definition.getAsJsonObject("mode_cost").getAsJsonObject(mode);
            Map<Mat,Integer> out=new LinkedHashMap<>();
            for(Map.Entry<String,JsonElement> e:cost.entrySet())out.put(Mat.parse(e.getKey()),e.getValue().getAsInt());
            return out;
        }
    }
    static final List<String> MODES=Collections.unmodifiableList(Arrays.asList("1v1","2v2","3v3","4v4","5v5"));
    static final Set<String> REQUIREMENTS=new HashSet<>(Arrays.asList("allow_obsidian","allow_bow","allow_knockback_enchant","max_pearls_per_life"));
    private final RushPlugin plugin;
    final JsonObject rules;
    final List<Offer> offers;
    /** One unspawned villager per open shop window: 1.9 merchants need an entity, never shown. */
    private static final class TradeSession {
        final Villager merchant; final List<Offer> offers; final int[] uses;
        TradeSession(Villager merchant,List<Offer> offers){this.merchant=merchant;this.offers=offers;uses=new int[offers.size()];}
    }
    private final Map<UUID,TradeSession> trades=new HashMap<>();

    RushItems(RushPlugin plugin) {
        this.plugin=plugin;
        rules=resource("gameplay.json").getAsJsonObject();
        if(plugin.config.has("gameplay"))for(Map.Entry<String,JsonElement> e:plugin.config.getAsJsonObject("gameplay").entrySet())rules.add(e.getKey(),e.getValue());
        for(String key:Arrays.asList("post_game_seconds","respawn_seconds","spawn_protection_seconds","starter_armor_protection","starter_chest_protection","generator_cap","item_despawn_seconds","sudden_death_seconds","time_limit_seconds"))
            if(Double.isNaN(rules.get(key).getAsDouble())||Double.isInfinite(rules.get(key).getAsDouble())||rules.get(key).getAsInt()<0)throw new IllegalArgumentException("Règle invalide : "+key);
        if(seconds("post_game_seconds")>600||seconds("respawn_seconds")>30||seconds("item_despawn_seconds")<1||seconds("generator_cap")<1)throw new IllegalArgumentException("Limites de jeu invalides");
        for(Map.Entry<String,JsonElement> entry:rules.getAsJsonObject("generator_seconds").entrySet())if(entry.getValue().getAsInt()<1)throw new IllegalArgumentException("Période de génération invalide");
        JsonArray source=plugin.config.has("shop")&&!plugin.config.get("shop").isJsonNull()?plugin.config.getAsJsonArray("shop"):resource("shop.json").getAsJsonArray();
        List<Offer> parsed=new ArrayList<>();Set<String> ids=new HashSet<>();
        for(JsonElement element:source) {
            JsonObject d=element.getAsJsonObject();
            Offer o=new Offer(d.get("id").getAsString(),d.get("category").getAsString(),Mat.parse(d.get("material").getAsString()),d.has("amount")?d.get("amount").getAsInt():1,d.get("label").getAsString(),d);
            if(d.has("requires")&&!REQUIREMENTS.contains(d.get("requires").getAsString()))throw new IllegalArgumentException("Condition inconnue : "+o.id);
            if(!ids.add(o.id)||!GameMap.SHOPS.contains(o.category)||o.amount<1||o.amount>o.material.type.getMaxStackSize())throw new IllegalArgumentException("Article invalide : "+o.id);
            for(String mode:MODES) {
                Map<Mat,Integer> cost=o.cost(mode);
                if(cost.isEmpty()||cost.size()>2)throw new IllegalArgumentException("Prix invalide : "+o.id);
                for(Map.Entry<Mat,Integer> e:cost.entrySet())if(e.getValue()<1||e.getValue()>e.getKey().type.getMaxStackSize())throw new IllegalArgumentException("Prix invalide : "+o.id);
            }
            parsed.add(o);
        }
        for(String category:GameMap.SHOPS){int count=0;for(Offer o:parsed)if(o.category.equals(category))count++;if(count>14)throw new IllegalArgumentException("14 articles maximum par catégorie : "+category);}
        if(seconds("sudden_death_seconds")<1||seconds("time_limit_seconds")<=seconds("sudden_death_seconds"))throw new IllegalArgumentException("La fin doit suivre la mort subite");
        for(String type:GameMap.RESOURCES)period(type);
        int bestOf=seconds("best_of");
        if(bestOf<1||bestOf>5||bestOf%2==0)throw new IllegalArgumentException("best_of : 1, 3 ou 5");
        for(String key:Arrays.asList("max_tnt_per_team","max_pearls_per_life","heart_bonus","heart_bonus_cap","round_end_seconds","diamond_first_spawn_seconds","starter_blocks","starter_feather_falling","first_spawn_feather_falling","chain_tnt_fuse_seconds"))if(seconds(key)<0)throw new IllegalArgumentException("Règle invalide : "+key);
        for(String key:Arrays.asList("tnt_damage_divisor","fall_damage_divisor"))if(Double.isNaN(number(key))||Double.isInfinite(number(key))||number(key)<1)throw new IllegalArgumentException("Diviseur invalide (1 minimum) : "+key);
        if(seconds("starter_pickaxe_uses")<1||seconds("starter_pickaxe_uses")>Material.STONE_PICKAXE.getMaxDurability())throw new IllegalArgumentException("Durabilité de la pioche de départ invalide");
        if(seconds("starter_blocks")>64)throw new IllegalArgumentException("64 blocs maximum au départ");
        for(Map.Entry<String,JsonElement> reward:rules.getAsJsonObject("extra_bed_rewards").entrySet()) {
            Mat.parse(reward.getKey());
            if(reward.getValue().getAsInt()<1||reward.getValue().getAsInt()>64)throw new IllegalArgumentException("Récompense de lit invalide");
        }
        offers=Collections.unmodifiableList(new ArrayList<>(parsed));
    }
    private JsonElement resource(String name) {
        try(Reader reader=new InputStreamReader(Objects.requireNonNull(plugin.getResource(name)),StandardCharsets.UTF_8)){return new JsonParser().parse(reader);}
        catch(IOException e){throw new IllegalStateException(name,e);}
    }
    int seconds(String key){return rules.get(key).getAsInt();}
    double number(String key){return rules.get(key).getAsDouble();}
    boolean enabled(String key){return rules.get(key).getAsBoolean();}
    int period(String type){return rules.getAsJsonObject("generator_seconds").get(type).getAsInt();}
    /** Offers locked by the MDT rules (obsidian, bow, pearls, knockback) are neither shown nor sold. */
    boolean available(Offer offer) {
        if(offer.definition.has("requires")){String rule=offer.definition.get("requires").getAsString();
            if(rule.startsWith("max_")?seconds(rule)<=0:!enabled(rule))return false;}
        return enabled("allow_knockback_enchant")||!offer.definition.has("enchantments")||!offer.definition.getAsJsonObject("enchantments").has("knockback");
    }

    // ------------------------------------------------------------------ item tags
    /** Plugin values kept in the item's NBT, under "Rush" (1.9 has no persistent data container). */
    static ItemStack tag(ItemStack stack,String key,String value) {
        net.minecraft.server.v1_9_R2.ItemStack nms=CraftItemStack.asNMSCopy(stack);
        if(nms==null)return stack;
        NBTTagCompound tag=nms.hasTag()?nms.getTag():new NBTTagCompound();
        NBTTagCompound rush=tag.getCompound("Rush");
        rush.setString(key,value);
        tag.set("Rush",rush);
        nms.setTag(tag);
        return CraftItemStack.asBukkitCopy(nms);
    }
    static String tag(ItemStack stack,String key) {
        if(stack==null||stack.getType()==Material.AIR||!stack.hasItemMeta())return null;
        net.minecraft.server.v1_9_R2.ItemStack nms=CraftItemStack.asNMSCopy(stack);
        if(nms==null||!nms.hasTag()||!nms.getTag().hasKeyOfType("Rush",10))return null;
        NBTTagCompound rush=nms.getTag().getCompound("Rush");
        return rush.hasKey(key)?rush.getString(key):null;
    }
    String id(ItemStack stack){String id=tag(stack,"item");return id==null?"":id;}
    boolean starter(ItemStack stack){return tag(stack,"starter")!=null;}
    int tier(ItemStack stack){String tier=tag(stack,"armor_tier");return tier==null?0:Integer.parseInt(tier);}

    /** End-of-game hotbar items, each running a /rush action: back to the lobby (the spawn); for admins, everyone to the lobby or a rematch. */
    static ItemStack leaveItem(){return endItem(Material.BED,"<green><bold>Retour au spawn</bold></green> <gray>(clic droit)","leave");}
    static ItemStack endGameItem(){return endItem(Material.BARRIER,"<red><bold>Renvoyer tout le monde au lobby</bold></red> <gray>(admin)","endgame");}
    static ItemStack rematchItem(){return endItem(Material.NETHER_STAR,"<gold><bold>Rematch</bold></gold> <gray>(admin, mêmes équipes)","rematch");}
    private static ItemStack endItem(Material material,String name,String action) {
        ItemStack stack=new ItemStack(material);ItemMeta meta=stack.getItemMeta();meta.setDisplayName(Text.item(name));
        stack.setItemMeta(meta);return tag(stack,"leave",action);
    }
    /** The /rush action of an end-of-game item, or null. */
    static String endAction(ItemStack stack){return tag(stack,"leave");}
    /** One display name per plain item kind (resources, blocks, food): every source uses it, so stacks keep merging. */
    static final Map<Mat,String> NAMES=new HashMap<>();
    static {
        NAMES.put(new Mat(Material.CLAY_BRICK,0),"<gold>Bronze");NAMES.put(new Mat(Material.IRON_INGOT,0),"<white>Fer");
        NAMES.put(new Mat(Material.GOLD_INGOT,0),"<yellow>Or");NAMES.put(new Mat(Material.DIAMOND,0),"<aqua>Diamant");
        NAMES.put(new Mat(Material.SANDSTONE,2),"<white>Grès lisse");
        NAMES.put(new Mat(Material.ENDER_STONE,0),"<white>Pierre de l’End");NAMES.put(new Mat(Material.DARK_OAK_FENCE,0),"<white>Barrière en chêne noir");
        NAMES.put(new Mat(Material.OBSIDIAN,0),"<white>Obsidienne");NAMES.put(new Mat(Material.TNT,0),"<red>TNT");NAMES.put(new Mat(Material.COOKED_BEEF,0),"<white>Steak");
        NAMES.put(new Mat(Material.GOLDEN_APPLE,0),"<gold>Pomme dorée");NAMES.put(new Mat(Material.FLINT_AND_STEEL,0),"<white>Briquet");
        NAMES.put(new Mat(Material.ENDER_PEARL,0),"<white>Perle de l’Ender");NAMES.put(new Mat(Material.ARROW,0),"<white>Flèche");
        NAMES.put(new Mat(Material.STAINED_CLAY,1),"<gold>Terre cuite orange");NAMES.put(new Mat(Material.STAINED_CLAY,6),"<light_purple>Terre cuite rose");
    }
    static ItemStack named(ItemStack stack) {
        String name=NAMES.get(Mat.of(stack));ItemMeta meta=stack.getItemMeta();
        if(name==null||meta==null)return stack;
        meta.setDisplayName(Text.item(name));stack.setItemMeta(meta);return stack;
    }
    ItemStack create(Offer offer,int side) {
        Mat kind=offer.definition.has("team_color")&&offer.material.type==Material.HARD_CLAY?new Mat(Material.STAINED_CLAY,side==0?1:6):offer.material;
        ItemStack stack=kind.stack(offer.amount);
        // Blocks carry only their material name, so bought, starter and broken blocks stack together.
        if(kind.type.isBlock())return named(stack);
        ItemMeta meta=stack.getItemMeta();
        meta.setDisplayName(Text.item(NAMES.containsKey(kind)?NAMES.get(kind):"<white>"+offer.label));
        JsonObject d=offer.definition;
        if(d.has("unbreakable"))meta.spigot().setUnbreakable(d.get("unbreakable").getAsBoolean());
        if(d.has("enchantments"))for(Map.Entry<String,JsonElement> entry:d.getAsJsonObject("enchantments").entrySet()) {
            Enchantment enchant=Mat.enchantment(entry.getKey());
            if(enchant==null)throw new IllegalArgumentException("Enchantement inconnu : "+entry.getKey());
            meta.addEnchant(enchant,entry.getValue().getAsInt(),true);
        }
        if(meta instanceof LeatherArmorMeta)((LeatherArmorMeta)meta).setColor(side==0?Color.ORANGE:Color.fromRGB(0xF38BAA));
        if(meta instanceof PotionMeta&&d.has("potion"))((PotionMeta)meta).setBasePotionData(Mat.potion(d.get("potion").getAsString()));
        stack.setItemMeta(meta);
        if(d.has("uses"))stack.setDurability((short)(kind.type.getMaxDurability()-d.get("uses").getAsInt()));
        stack=tag(stack,"item",offer.id);
        if(d.has("armor_tier"))stack=tag(stack,"armor_tier",String.valueOf(d.get("armor_tier").getAsInt()));
        return stack;
    }
    ItemStack starter(Material material,int side,int protection,String name) {
        ItemStack stack=new ItemStack(material);ItemMeta meta=stack.getItemMeta();meta.spigot().setUnbreakable(true);
        meta.setDisplayName(Text.item("<white>"+name));
        if(meta instanceof LeatherArmorMeta)((LeatherArmorMeta)meta).setColor(side==0?Color.ORANGE:Color.fromRGB(0xF38BAA));
        if(protection>0)meta.addEnchant(Enchantment.PROTECTION_ENVIRONMENTAL,protection,true);
        stack.setItemMeta(meta);return tag(stack,"starter","1");
    }
    void equipStarter(Player p,int side,boolean firstSpawn) {
        ItemStack boots=starter(Material.LEATHER_BOOTS,side,0,"Bottes de départ");
        int feather=seconds(firstSpawn?"first_spawn_feather_falling":"starter_feather_falling");
        if(feather>0)boots.addUnsafeEnchantment(Enchantment.PROTECTION_FALL,feather);
        p.getInventory().setBoots(boots);
        p.getInventory().setLeggings(starter(Material.LEATHER_LEGGINGS,side,0,"Pantalon de départ"));
        p.getInventory().setHelmet(starter(Material.LEATHER_HELMET,side,0,"Casque de départ"));
        ItemStack pickaxe=new ItemStack(Material.STONE_PICKAXE);
        pickaxe.addUnsafeEnchantment(Enchantment.DIG_SPEED,2);
        ItemMeta meta=pickaxe.getItemMeta();meta.setDisplayName(Text.item("<white>Pioche de départ"));pickaxe.setItemMeta(meta);
        pickaxe.setDurability((short)(Material.STONE_PICKAXE.getMaxDurability()-seconds("starter_pickaxe_uses")));
        p.getInventory().setItem(0,pickaxe);
        if(seconds("starter_blocks")>0)p.getInventory().setItem(1,named(new ItemStack(Material.SANDSTONE,seconds("starter_blocks"),(short)2)));
    }
    /** Items of this material in the main inventory and hotbar. */
    static int amount(Player p,Material material){int sum=0;for(ItemStack i:p.getInventory().getStorageContents())if(i!=null&&i.getType()==material)sum+=i.getAmount();return sum;}
    String price(Offer offer,String mode){
        List<String> parts=new ArrayList<>();
        for(Map.Entry<Mat,Integer> e:offer.cost(mode).entrySet())parts.add(e.getValue()+" "+Menus.currency(e.getKey().type));
        return String.join(" + ",parts);
    }

    // ------------------------------------------------------------------ trades
    void openTrades(Player p,String category) {
        if(!plugin.arena.canShop(p))return;
        List<Offer> catalogue=new ArrayList<>();for(Offer o:offers)if(o.category.equals(category)&&available(o))catalogue.add(o);
        EntityVillager handle=new EntityVillager(((CraftWorld)p.getWorld()).getHandle());
        Location at=p.getLocation();handle.setPosition(at.getX(),at.getY(),at.getZ());  // Trade sounds play at the player.
        Villager merchant=(Villager)handle.getBukkitEntity();
        merchant.setCustomName(Text.legacy("<gold>"+GameMap.shopLabel(category)));
        List<MerchantRecipe> recipes=new ArrayList<>();
        for(Offer offer:catalogue) {
            MerchantRecipe recipe=new MerchantRecipe(create(offer,plugin.arena.side(p)),0,Integer.MAX_VALUE,false);
            List<ItemStack> ingredients=new ArrayList<>();
            for(Map.Entry<Mat,Integer> e:offer.cost(plugin.arena.mode()).entrySet())ingredients.add(e.getKey().stack(e.getValue()));
            recipe.setIngredients(ingredients);
            recipes.add(recipe);
        }
        merchant.setRecipes(recipes);
        // CraftBukkit 1.9.4 builds the server recipe without the experience flag (rewardExp stays true), so each trade
        // dropped experience orbs at the merchant, which stands at the player. The 1.21 shop gave none.
        for(int i=0;i<merchant.getRecipeCount();i++)merchant.getRecipe(i).setExperienceReward(false);
        p.closeInventory();  // Before the new session: closing the previous window ends its session.
        trades.put(p.getUniqueId(),new TradeSession(merchant,catalogue));
        if(p.openMerchant(merchant,true)==null)trades.remove(p.getUniqueId());
    }
    /**
     * As 1.21 does, closing a window puts the merchant's payment slots and the item held on the cursor back in the
     * inventory. 1.9 throws them in front of the player (ContainerMerchant/Container.b), possibly into the void.
     * This event fires before those drops; a dead player still drops them, as in 1.21.
     */
    @EventHandler public void closeTrade(InventoryCloseEvent e) {
        if(e.getInventory().getType()==InventoryType.MERCHANT)trades.remove(e.getPlayer().getUniqueId());
        if(!(e.getPlayer() instanceof Player))return;
        Player p=(Player)e.getPlayer();
        if(p.isDead()||p.getHealth()<=0)return;
        List<ItemStack> back=new ArrayList<>();
        if(e.getInventory().getType()==InventoryType.MERCHANT)for(int slot=0;slot<2;slot++) {
            ItemStack item=e.getInventory().getItem(slot);
            if(item!=null&&item.getType()!=Material.AIR){back.add(item);e.getInventory().setItem(slot,null);}
        }
        ItemStack cursor=e.getView().getCursor();
        if(cursor!=null&&cursor.getType()!=Material.AIR){back.add(cursor);e.getView().setCursor(null);}
        if(back.isEmpty())return;
        for(ItemStack left:p.getInventory().addItem(back.toArray(new ItemStack[0])).values())p.getWorld().dropItem(p.getLocation(),left);
        Bukkit.getScheduler().runTask(plugin,p::updateInventory);
    }
    private boolean trading(Player p) {
        return trades.containsKey(p.getUniqueId())&&p.getOpenInventory().getTopInventory().getType()==InventoryType.MERCHANT;
    }
    /** Taking the result (slot 2) buys it; vanilla consumes the two payment slots. Shift-click may buy several. */
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void trade(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player)||e.getRawSlot()!=2)return;
        Player p=(Player)e.getWhoClicked();
        if(!trading(p)||e.getCurrentItem()==null||e.getCurrentItem().getType()==Material.AIR)return;
        TradeSession session=trades.get(p.getUniqueId());
        int index=((MerchantInventory)e.getView().getTopInventory()).getSelectedRecipeIndex();
        if(!plugin.arena.canShop(p)||plugin.moderation.isFrozen(p)||index<0||index>=session.offers.size()||!available(session.offers.get(index))){
            e.setCancelled(true);Bukkit.getScheduler().runTask(plugin,p::updateInventory);return;
        }
        Bukkit.getScheduler().runTask(plugin,()->settle(p,session));
    }
    /** One shop_purchase event per trade use since the last check. */
    private void settle(Player p,TradeSession session) {
        for(int i=0;i<session.offers.size();i++) {
            int uses=session.merchant.getRecipe(i).getUses();
            Offer offer=session.offers.get(i);
            for(int n=session.uses[i];n<uses;n++)
                plugin.event("shop_purchase",RushPlugin.fields("player",p.getUniqueId().toString(),"item",offer.id,"cost",price(offer,plugin.arena.mode()),"trade",true,"auto_equipped",false),true);
            session.uses[i]=Math.max(session.uses[i],uses);
        }
    }
    /** Vanilla shift-click only moves items inside the player's inventory: send them to the two trade slots instead. */
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void shiftToTrade(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player)||!e.isShiftClick())return;
        Player p=(Player)e.getWhoClicked();
        if(!trading(p))return;
        MerchantInventory inv=(MerchantInventory)e.getView().getTopInventory();
        if(e.getRawSlot()<inv.getSize())return;
        ItemStack item=e.getCurrentItem();if(item==null||item.getType()==Material.AIR||starter(item))return;
        e.setCancelled(true);
        ItemStack rest=item.clone();
        for(int pass=0;pass<2;pass++)for(int slot=0;slot<2&&rest.getAmount()>0;slot++) {
            ItemStack in=inv.getItem(slot);
            if(pass==0&&in!=null&&in.getType()!=Material.AIR&&in.isSimilar(rest)) {
                int move=Math.min(rest.getAmount(),in.getMaxStackSize()-in.getAmount());
                if(move>0){in.setAmount(in.getAmount()+move);inv.setItem(slot,in);rest.setAmount(rest.getAmount()-move);}
            } else if(pass==1&&(in==null||in.getType()==Material.AIR)){inv.setItem(slot,rest.clone());rest.setAmount(0);}
        }
        e.setCurrentItem(rest.getAmount()>0?rest:null);
        Bukkit.getScheduler().runTask(plugin,p::updateInventory);
    }
}
