package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryCloseEvent;
import io.papermc.paper.event.player.PlayerPurchaseEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.TradeSelectEvent;
import java.util.*;

/** Configurable recipes, tagged starter equipment and native, multi-currency trades. */
final class RushItems implements Listener {
    record Offer(String id,String category,Material material,int amount,String label,JsonObject definition) {
        Map<Material,Integer> cost(String mode) {
            JsonObject cost=definition.getAsJsonObject("cost");
            if(definition.has("mode_cost")&&definition.getAsJsonObject("mode_cost").has(mode))cost=definition.getAsJsonObject("mode_cost").getAsJsonObject(mode);
            Map<Material,Integer> out=new LinkedHashMap<>();
            cost.entrySet().forEach(e->out.put(Material.valueOf(e.getKey()),e.getValue().getAsInt()));return out;
        }
    }
    static final List<String> MODES=List.of("1v1","2v2","3v3","4v4","5v5");
    static final Set<String> REQUIREMENTS=Set.of("allow_obsidian","allow_bow","allow_knockback_enchant","max_pearls_per_life");
    private final RushPlugin plugin;
    final JsonObject rules;
    final List<Offer> offers;
    private final NamespacedKey itemKey,starterKey,tierKey;
    private record TradeSession(Merchant merchant,List<Offer> offers) {}
    private final Map<UUID,TradeSession> trades=new HashMap<>();

    RushItems(RushPlugin plugin) {
        this.plugin=plugin;itemKey=new NamespacedKey(plugin,"item");starterKey=new NamespacedKey(plugin,"starter");tierKey=new NamespacedKey(plugin,"armor_tier");
        rules=resource("gameplay.json").getAsJsonObject();
        if(plugin.config.has("gameplay"))plugin.config.getAsJsonObject("gameplay").entrySet().forEach(e->rules.add(e.getKey(),e.getValue()));
        for(String key:List.of("post_game_seconds","respawn_seconds","spawn_protection_seconds","starter_armor_protection","starter_chest_protection","generator_cap","item_despawn_seconds","sudden_death_seconds","time_limit_seconds"))
            if(!Double.isFinite(rules.get(key).getAsDouble())||rules.get(key).getAsInt()<0)throw new IllegalArgumentException("Règle invalide : "+key);
        if(seconds("post_game_seconds")>600||seconds("respawn_seconds")>30||seconds("item_despawn_seconds")<1||seconds("generator_cap")<1)throw new IllegalArgumentException("Limites de jeu invalides");
        for(var entry:rules.getAsJsonObject("generator_seconds").entrySet())if(entry.getValue().getAsInt()<1)throw new IllegalArgumentException("Période de génération invalide");
        JsonArray source=plugin.config.has("shop")&&!plugin.config.get("shop").isJsonNull()?plugin.config.getAsJsonArray("shop"):resource("shop.json").getAsJsonArray();
        List<Offer> parsed=new ArrayList<>();Set<String> ids=new HashSet<>();
        for(JsonElement element:source) {
            JsonObject d=element.getAsJsonObject();
            Offer o=new Offer(d.get("id").getAsString(),d.get("category").getAsString(),Material.valueOf(d.get("material").getAsString()),d.has("amount")?d.get("amount").getAsInt():1,d.get("label").getAsString(),d);
            if(d.has("requires")&&!REQUIREMENTS.contains(d.get("requires").getAsString()))throw new IllegalArgumentException("Condition inconnue : "+o.id);
            if(!ids.add(o.id)||!GameMap.SHOPS.contains(o.category)||o.amount<1||o.amount>o.material.getMaxStackSize())throw new IllegalArgumentException("Article invalide : "+o.id);
            for(String mode:MODES)if(o.cost(mode).isEmpty()||o.cost(mode).size()>2||o.cost(mode).entrySet().stream().anyMatch(e->e.getValue()<1||e.getValue()>e.getKey().getMaxStackSize()))throw new IllegalArgumentException("Prix invalide : "+o.id);
            parsed.add(o);
        }
        for(String category:GameMap.SHOPS)if(parsed.stream().filter(o->o.category.equals(category)).count()>14)throw new IllegalArgumentException("14 articles maximum par catégorie : "+category);
        if(seconds("sudden_death_seconds")<1||seconds("time_limit_seconds")<=seconds("sudden_death_seconds"))throw new IllegalArgumentException("La fin doit suivre la mort subite");
        for(String type:GameMap.RESOURCES)period(type);
        int bestOf=seconds("best_of");
        if(bestOf<1||bestOf>5||bestOf%2==0)throw new IllegalArgumentException("best_of : 1, 3 ou 5");
        for(String key:List.of("max_tnt_per_team","max_pearls_per_life","heart_bonus","heart_bonus_cap","round_end_seconds","diamond_first_spawn_seconds","starter_blocks","starter_feather_falling","first_spawn_feather_falling","chain_tnt_fuse_seconds"))if(seconds(key)<0)throw new IllegalArgumentException("Règle invalide : "+key);
        for(String key:List.of("tnt_damage_divisor","fall_damage_divisor"))if(!Double.isFinite(number(key))||number(key)<1)throw new IllegalArgumentException("Diviseur invalide (1 minimum) : "+key);
        if(seconds("starter_pickaxe_uses")<1||seconds("starter_pickaxe_uses")>Material.STONE_PICKAXE.getMaxDurability())throw new IllegalArgumentException("Durabilité de la pioche de départ invalide");
        if(seconds("starter_blocks")>64)throw new IllegalArgumentException("64 blocs maximum au départ");
        for(var reward:rules.getAsJsonObject("extra_bed_rewards").entrySet()) {
            Material material=Material.valueOf(reward.getKey());
            if(!material.isItem()||material.isAir()||reward.getValue().getAsInt()<1||reward.getValue().getAsInt()>64)throw new IllegalArgumentException("Récompense de lit invalide");
        }
        offers=List.copyOf(parsed);
    }
    private JsonElement resource(String name) {
        try(var reader=new InputStreamReader(Objects.requireNonNull(plugin.getResource(name)),StandardCharsets.UTF_8)){return JsonParser.parseReader(reader);}
        catch(IOException e){throw new IllegalStateException(name,e);}
    }
    int seconds(String key){return rules.get(key).getAsInt();}
    double number(String key){return rules.get(key).getAsDouble();}
    boolean enabled(String key){return rules.get(key).getAsBoolean();}
    int period(String type){return rules.getAsJsonObject("generator_seconds").get(type).getAsInt();}    /** Offers locked by the MDT rules (obsidian, bow, pearls, knockback) are neither shown nor sold. */
    boolean available(Offer offer) {
        if(offer.definition.has("requires")){String rule=offer.definition.get("requires").getAsString();
            if(rule.startsWith("max_")?seconds(rule)<=0:!enabled(rule))return false;}
        return enabled("allow_knockback_enchant")||!offer.definition.has("enchantments")||!offer.definition.getAsJsonObject("enchantments").has("knockback");
    }
    String id(ItemStack stack){return stack==null||!stack.hasItemMeta()?"":stack.getItemMeta().getPersistentDataContainer().getOrDefault(itemKey,PersistentDataType.STRING,"");}
    boolean starter(ItemStack stack){return stack!=null&&stack.hasItemMeta()&&stack.getItemMeta().getPersistentDataContainer().has(starterKey);}
    int tier(ItemStack stack){return stack==null||!stack.hasItemMeta()?0:stack.getItemMeta().getPersistentDataContainer().getOrDefault(tierKey,PersistentDataType.INTEGER,0);}

    private static final org.bukkit.NamespacedKey LEAVE=new org.bukkit.NamespacedKey("rush","leave");
    /** End-of-game hotbar items, each running a /rush action: back to the lobby (the spawn); for admins, everyone to the lobby or a rematch. */
    static ItemStack leaveItem(){return endItem(Material.RED_BED,"<green><bold>Retour au spawn</bold></green> <gray>(clic droit)","leave");}
    static ItemStack endGameItem(){return endItem(Material.BARRIER,"<red><bold>Renvoyer tout le monde au lobby</bold></red> <gray>(admin)","endgame");}
    static ItemStack rematchItem(){return endItem(Material.NETHER_STAR,"<gold><bold>Rematch</bold></gold> <gray>(admin, mêmes équipes)","rematch");}
    private static ItemStack endItem(Material material,String name,String action) {
        ItemStack stack=new ItemStack(material);ItemMeta meta=stack.getItemMeta();meta.displayName(Text.item(name));
        meta.getPersistentDataContainer().set(LEAVE,PersistentDataType.STRING,action);stack.setItemMeta(meta);return stack;
    }
    /** The /rush action of an end-of-game item, or null. */
    static String endAction(ItemStack stack){return stack==null||!stack.hasItemMeta()?null:stack.getItemMeta().getPersistentDataContainer().get(LEAVE,PersistentDataType.STRING);}
    /** One display name per plain material (resources, blocks, food): every source uses it, so stacks keep merging. */
    static final Map<Material,String> NAMES=Map.ofEntries(
        Map.entry(Material.BRICK,"<#d08a4b>Bronze"),Map.entry(Material.IRON_INGOT,"<white>Fer"),
        Map.entry(Material.GOLD_INGOT,"<yellow>Or"),Map.entry(Material.DIAMOND,"<aqua>Diamant"),
        Map.entry(Material.CUT_SANDSTONE,"<white>Grès lisse"),Map.entry(Material.SMOOTH_SANDSTONE,"<white>Grès lisse"),
        Map.entry(Material.END_STONE,"<white>Pierre de l’End"),Map.entry(Material.DARK_OAK_FENCE,"<white>Barrière en chêne noir"),Map.entry(Material.OBSIDIAN,"<white>Obsidienne"),
        Map.entry(Material.TNT,"<red>TNT"),Map.entry(Material.COOKED_BEEF,"<white>Steak"),
        Map.entry(Material.GOLDEN_APPLE,"<gold>Pomme dorée"),Map.entry(Material.FLINT_AND_STEEL,"<white>Briquet"),
        Map.entry(Material.ENDER_PEARL,"<white>Perle de l’Ender"),Map.entry(Material.ARROW,"<white>Flèche"),
        Map.entry(Material.ORANGE_TERRACOTTA,"<gold>Terre cuite orange"),Map.entry(Material.PINK_TERRACOTTA,"<light_purple>Terre cuite rose"));
    static ItemStack named(ItemStack stack) {
        String name=NAMES.get(stack.getType());ItemMeta meta=stack.getItemMeta();
        if(name==null||meta==null)return stack;
        meta.displayName(Text.item(name));stack.setItemMeta(meta);return stack;
    }
    ItemStack create(Offer offer,int side) {
        Material material=offer.definition.has("team_color")&&offer.material==Material.TERRACOTTA?(side==0?Material.ORANGE_TERRACOTTA:Material.PINK_TERRACOTTA):offer.material;
        ItemStack stack=new ItemStack(material,offer.amount);ItemMeta meta=stack.getItemMeta();
        // Blocks carry only their material name, so bought, starter and broken blocks stack together.
        if(material.isBlock())return named(stack);
        meta.displayName(Text.item(NAMES.getOrDefault(material,"<white>"+offer.label)));
        meta.getPersistentDataContainer().set(itemKey,PersistentDataType.STRING,offer.id);
        JsonObject d=offer.definition;
        if(d.has("armor_tier"))meta.getPersistentDataContainer().set(tierKey,PersistentDataType.INTEGER,d.get("armor_tier").getAsInt());
        if(d.has("unbreakable"))meta.setUnbreakable(d.get("unbreakable").getAsBoolean());
        if(d.has("enchantments"))for(var entry:d.getAsJsonObject("enchantments").entrySet()) {
            Enchantment enchant=Registry.ENCHANTMENT.get(NamespacedKey.minecraft(entry.getKey()));
            if(enchant==null)throw new IllegalArgumentException("Enchantement inconnu : "+entry.getKey());
            meta.addEnchant(enchant,entry.getValue().getAsInt(),true);
        }
        if(meta instanceof LeatherArmorMeta leather)leather.setColor(side==0?Color.ORANGE:Color.fromRGB(0xF38BAA));
        if(meta instanceof PotionMeta potion&&d.has("potion"))potion.setBasePotionType(PotionType.valueOf(d.get("potion").getAsString()));
        if(meta instanceof Damageable damageable&&d.has("uses"))damageable.setDamage(offer.material.getMaxDurability()-d.get("uses").getAsInt());
        stack.setItemMeta(meta);return stack;
    }
    ItemStack starter(Material material,int side,int protection,String name) {
        ItemStack stack=new ItemStack(material);ItemMeta meta=stack.getItemMeta();meta.setUnbreakable(true);
        meta.displayName(Text.item("<white>"+name));
        meta.getPersistentDataContainer().set(starterKey,PersistentDataType.BYTE,(byte)1);
        if(meta instanceof LeatherArmorMeta leather)leather.setColor(side==0?Color.ORANGE:Color.fromRGB(0xF38BAA));
        if(protection>0)meta.addEnchant(Enchantment.PROTECTION,protection,true);
        stack.setItemMeta(meta);return stack;
    }
    void equipStarter(Player p,int side,boolean firstSpawn) {
        ItemStack boots=starter(Material.LEATHER_BOOTS,side,0,"Bottes de départ");
        boots.addUnsafeEnchantment(Enchantment.FEATHER_FALLING,seconds(firstSpawn?"first_spawn_feather_falling":"starter_feather_falling"));
        p.getInventory().setBoots(boots);
        p.getInventory().setLeggings(starter(Material.LEATHER_LEGGINGS,side,0,"Pantalon de départ"));
        p.getInventory().setHelmet(starter(Material.LEATHER_HELMET,side,0,"Casque de départ"));
        ItemStack pickaxe=new ItemStack(Material.STONE_PICKAXE);
        pickaxe.addUnsafeEnchantment(Enchantment.EFFICIENCY,2);
        Damageable meta=(Damageable)pickaxe.getItemMeta();meta.displayName(Text.item("<white>Pioche de départ"));
        meta.setDamage(Material.STONE_PICKAXE.getMaxDurability()-seconds("starter_pickaxe_uses"));pickaxe.setItemMeta(meta);
        p.getInventory().setItem(0,pickaxe);
        if(seconds("starter_blocks")>0)p.getInventory().setItem(1,named(new ItemStack(Material.CUT_SANDSTONE,seconds("starter_blocks"))));
    }
    static int amount(Player p,Material material){return Arrays.stream(p.getInventory().getStorageContents()).filter(Objects::nonNull).filter(i->i.isSimilar(new ItemStack(material))).mapToInt(ItemStack::getAmount).sum();}
    String price(Offer offer,String mode){return String.join(" + ",offer.cost(mode).entrySet().stream().map(e->e.getValue()+" "+Menus.currency(e.getKey())).toList());}

    void openTrades(Player p,String category) {
        if(!plugin.arena.canShop(p))return;
        List<Offer> catalogue=offers.stream().filter(o->o.category.equals(category)&&available(o)).toList();
        Merchant merchant=Bukkit.createMerchant(Text.mm("<gold>"+GameMap.shopLabel(category)));
        List<MerchantRecipe> recipes=new ArrayList<>();
        for(Offer offer:catalogue) {
            MerchantRecipe recipe=new MerchantRecipe(create(offer,plugin.arena.side(p)),0,Integer.MAX_VALUE,false);
            recipe.setIngredients(offer.cost(plugin.arena.mode()).entrySet().stream().map(e->new ItemStack(e.getKey(),e.getValue())).toList());
            recipe.setPriceMultiplier(0);recipe.setIgnoreDiscounts(true);
            recipes.add(recipe);
        }
        merchant.setRecipes(recipes);
        trades.put(p.getUniqueId(),new TradeSession(merchant,catalogue));
        if(p.openMerchant(merchant,true)==null)trades.remove(p.getUniqueId());
    }
    @EventHandler public void closeTrade(InventoryCloseEvent e) {
        TradeSession session=trades.get(e.getPlayer().getUniqueId());
        if(session!=null&&e.getInventory() instanceof MerchantInventory inv&&inv.getMerchant().equals(session.merchant))
            trades.remove(e.getPlayer().getUniqueId());
    }
    /** Vanilla consumes the two input slots only when the player takes the result. */
    @EventHandler(ignoreCancelled=true) public void trade(PlayerPurchaseEvent e) {
        Player p=e.getPlayer();TradeSession session=trades.get(p.getUniqueId());
        if(session==null||!e.getMerchant().equals(session.merchant))return;
        if(!plugin.arena.canShop(p)||plugin.moderation.isFrozen(p)){e.setCancelled(true);return;}
        int index=p.getOpenInventory().getTopInventory() instanceof MerchantInventory inv?inv.getSelectedRecipeIndex():-1;
        if(index<0||index>=session.offers.size()){e.setCancelled(true);return;}
        Offer offer=session.offers.get(index);
        if(!available(offer)){e.setCancelled(true);return;}
        e.setRewardExp(false);e.setIncreaseTradeUses(false);
        plugin.event("shop_purchase",Map.of("player",p.getUniqueId().toString(),"item",offer.id,"cost",price(offer,plugin.arena.mode()),"trade",true,"auto_equipped",false),true);
    }
    private boolean trading(Player p) {
        TradeSession session=trades.get(p.getUniqueId());
        return session!=null&&p.getOpenInventory().getTopInventory() instanceof MerchantInventory inv&&inv.getMerchant().equals(session.merchant);
    }
    /** Vanilla shift-click only moves items inside the player's inventory: send them to the two trade slots instead. */
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void shiftToTrade(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player p)||!trading(p)||!e.isShiftClick())return;
        MerchantInventory inv=(MerchantInventory)e.getView().getTopInventory();
        if(e.getClickedInventory()==null||e.getClickedInventory().equals(inv))return;
        ItemStack item=e.getCurrentItem();if(item==null||item.getType().isAir()||starter(item))return;
        e.setCancelled(true);
        ItemStack rest=item.clone();
        for(int pass=0;pass<2;pass++)for(int slot=0;slot<2&&rest.getAmount()>0;slot++) {
            ItemStack in=inv.getItem(slot);
            if(pass==0&&in!=null&&in.isSimilar(rest)) {
                int move=Math.min(rest.getAmount(),in.getMaxStackSize()-in.getAmount());
                if(move>0){in.setAmount(in.getAmount()+move);inv.setItem(slot,in);rest.setAmount(rest.getAmount()-move);}
            } else if(pass==1&&(in==null||in.getType().isAir())){inv.setItem(slot,rest.clone());rest.setAmount(0);}
        }
        e.setCurrentItem(rest.getAmount()>0?rest:null);
    }
    /** Choosing another trade must not fill the slots by itself: vanilla does, so give the items back next tick. */
    /** Keys 1-9 over a payment slot swap it with that hotbar slot, done here so old clients (ViaVersion) get it too. */
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void hotbarToTrade(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player p)||!trading(p)||e.getClick()!=org.bukkit.event.inventory.ClickType.NUMBER_KEY)return;
        MerchantInventory inv=(MerchantInventory)e.getView().getTopInventory();
        int slot=e.getSlot(),key=e.getHotbarButton();
        if(!inv.equals(e.getClickedInventory())||slot<0||slot>1||key<0||key>8)return;
        ItemStack hot=p.getInventory().getItem(key),in=inv.getItem(slot);
        if(starter(hot))return;
        e.setCancelled(true);
        inv.setItem(slot,hot==null||hot.getType().isAir()?null:hot.clone());
        p.getInventory().setItem(key,in==null||in.getType().isAir()?null:in.clone());
        Bukkit.getScheduler().runTask(plugin,p::updateInventory);
    }
    private static ItemStack[] copy(ItemStack[] items){ItemStack[] out=new ItemStack[items.length];for(int i=0;i<items.length;i++)out[i]=items[i]==null?null:items[i].clone();return out;}
    /** Amount per distinct item (meta included), over several inventories. */
    private static Map<ItemStack,Integer> count(ItemStack[]... groups){
        Map<ItemStack,Integer> total=new HashMap<>();
        for(ItemStack[] group:groups)for(ItemStack item:group)if(item!=null&&!item.getType().isAir())total.merge(item.asOne(),item.getAmount(),Integer::sum);
        return total;
    }
    /** Vanilla sends the payment back to the inventory then auto-fills the new trade: undo both, every item stays in its slot. */
    @EventHandler public void selectTrade(TradeSelectEvent e) {
        if(!(e.getWhoClicked() instanceof Player p)||!trading(p))return;
        MerchantInventory before=e.getInventory();
        ItemStack[] kept=new ItemStack[2];
        for(int slot=0;slot<2;slot++){ItemStack in=before.getItem(slot);kept[slot]=in==null||in.getType().isAir()?null:in.clone();}
        ItemStack[] storage=copy(p.getInventory().getStorageContents());
        Bukkit.getScheduler().runTask(plugin,()->{
            if(!trading(p))return;
            MerchantInventory inv=(MerchantInventory)p.getOpenInventory().getTopInventory();
            // Usual case: vanilla only shuffled items between the inventory and the two slots, so put every slot back as it was.
            ItemStack[] now=p.getInventory().getStorageContents();
            if(count(storage,kept).equals(count(now,new ItemStack[]{inv.getItem(0),inv.getItem(1)}))) {
                p.getInventory().setStorageContents(storage);inv.setItem(0,kept[0]);inv.setItem(1,kept[1]);
                p.updateInventory();return;
            }
            // Something was picked up meanwhile: restore by item type, nothing lost.
            List<ItemStack> back=new ArrayList<>();
            for(int slot=0;slot<2;slot++){ItemStack in=inv.getItem(slot);if(in!=null&&!in.getType().isAir())back.add(in.clone());inv.setItem(slot,null);}
            List<ItemStack> over=new ArrayList<>();
            for(ItemStack in:back)over.addAll(p.getInventory().addItem(in).values());
            for(int slot=0;slot<2;slot++){if(kept[slot]==null)continue;
                int missing=p.getInventory().removeItem(kept[slot].clone()).values().stream().mapToInt(ItemStack::getAmount).sum();
                int amount=kept[slot].getAmount()-missing;
                if(amount>0){ItemStack put=kept[slot].clone();put.setAmount(amount);inv.setItem(slot,put);}}
            for(ItemStack left:over)p.getInventory().addItem(left).values().forEach(drop->p.getWorld().dropItem(p.getLocation(),drop));
            p.updateInventory();
        });
    }
}
