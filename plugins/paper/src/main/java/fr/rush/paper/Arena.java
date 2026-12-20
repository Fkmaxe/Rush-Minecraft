package fr.rush.paper;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.google.gson.*;
import net.minecraft.server.v1_9_R2.AxisAlignedBB;
import net.minecraft.server.v1_9_R2.MinecraftServer;
import net.minecraft.server.v1_9_R2.Vec3D;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.v1_9_R2.CraftWorld;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftEntity;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftLivingEntity;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftPlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scoreboard.*;
import org.bukkit.util.Vector;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * One Rush MDT match on one map: rounds (best of N), destructible beds, PvP, generators,
 * shop NPCs and the in-game HUD.
 */
final class Arena implements Listener {
    /** Live state of a map bed: initial owner (-1 neutral) and whether it still stands. */
    static final class BedState { final GameMap.Bed node; final int owner; boolean active=true;
        BedState(GameMap.Bed node){this.node=node;owner=node.owner;} }
    /** A player's latest motion, from his moves or a blast. */
    private static final class Motion { final TntPhysics.Velocity velocity; final int tick; final boolean blast;
        Motion(TntPhysics.Velocity velocity,int tick,boolean blast){this.velocity=velocity;this.tick=tick;this.blast=blast;} }
    /** Legacy knockback of a hit, sent in place of the vanilla one by the velocity event of the same tick. */
    private static final class Knock { final Vector velocity; final int tick;
        Knock(Vector velocity,int tick){this.velocity=velocity;this.tick=tick;} }
    /** Training: a TNT jump being measured, from its take-off; more TNT may boost it before landing. */
    private static final class Flight { final Location start; final int tick; double top; int boosts=1;
        Flight(Location start,int tick){this.start=start;this.tick=tick;top=start.getY();} }
    private static final int JOIN_TIMEOUT=120;
    /** Training refills TNT and blocks up to a full stack every second. */
    private static final int TRAINING_STACK=64;
    /** Training: a player this far below the build floor is brought back. */
    private static final int TRAINING_VOID_MARGIN=5;
    /**
     * Training: TNT jumps alone or with one's party on a game map. Same physics, rules and build limits, but no
     * damage, no beds to break, no shops nor generators; unlimited TNT and blocks; the void brings the player back
     * to his last take-off; each jump is measured. Never ends by itself before the time limit.
     */
    private final boolean training;
    private final Map<UUID,Location> takeoffs=new HashMap<>();
    private final Map<UUID,Flight> flights=new HashMap<>();
    private final Map<UUID,Double> bestJumps=new HashMap<>();
    private final int suddenDeath,timeLimit;
    private final RushPlugin plugin;
    final GameMap map;
    private final String mode;
    private final Map<UUID,Integer> sides=new HashMap<>();
    private final Map<UUID,int[]> stats=new HashMap<>();
    private final Set<UUID> eliminated=new HashSet<>();
    private final Set<UUID> fellInVoid=new HashSet<>();
    /** Players whose death was counted, until they respawn. */
    private final Set<UUID> dead=new HashSet<>();
    private final Set<UUID> spawned=new HashSet<>();
    private final int[] destroyedBeds={0,0};
    private final Set<String> placed=new HashSet<>();
    /** Map blocks players may mine (type id and data, as 1.9 stores them); restored at the next round. */
    private final Map<String,int[]> mined=new HashMap<>();
    /** Dead players waiting on their bed: hidden from everyone, motionless, not spectators. */
    private final Set<UUID> respawning=new HashSet<>();
    private final Map<UUID,UUID> lastAttacker=new HashMap<>();
    private final Map<UUID,Long> lastHit=new HashMap<>();
    private final Map<UUID,Long> protectedUntil=new HashMap<>();
    private final Map<UUID,GameMap.Npc> npcEntities=new HashMap<>();
    /** Shop villagers and the spot each one keeps: 1.9 still lets a villager without AI fall or be pushed. */
    private final Map<Entity,Location> npcHomes=new HashMap<>();
    /** Chunks holding a shop villager stay loaded, so the villagers are never saved nor reloaded. */
    private final Set<Long> npcChunks=new HashSet<>();
    private final Set<UUID> spectators=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final List<BedState> beds=new ArrayList<>();
    private final Set<UUID> forfeited=new HashSet<>();
    private final Map<UUID,Integer> pearls=new HashMap<>();
    /** Ticks per generator and resource: a "tout" generator keeps one schedule per resource. */
    private final Map<GameMap.Gen,Map<String,Integer>> genTicks=new HashMap<>();
    private final Map<UUID,ArmorStand> tntLabels=new HashMap<>();
    /** Each player's latest motion, from his moves or a blast: the server keeps no client velocity for a push to add to. */
    private final Map<UUID,Motion> motions=new HashMap<>();
    private final Map<UUID,Knock> knocks=new HashMap<>();
    /** Refuses impossible clicks, watches the rest and alerts the staff. */
    private final AntiCheat guard;
    private static final int VANILLA_FUSE=80;
    private final double[] maxHealth={20,20};
    private final int[] roundWins={0,0};
    private final int bestOf;
    private String state="waiting";
    private int seconds, countdown=5, elapsed, round=1, roundEnd, generatorTicks, postGame;
    private boolean sending;
    private JsonObject result;
    private String abortReason;
    private Scoreboard board;
    private Sidebar sidebar;
    private final Team[] teams=new Team[2];

    Arena(RushPlugin plugin) {
        this.plugin=plugin;
        suddenDeath=plugin.items.seconds("sudden_death_seconds");timeLimit=plugin.items.seconds("time_limit_seconds");
        JsonObject match=plugin.config.getAsJsonObject("match");
        map=GameMap.parse(match.getAsJsonObject("map"));
        mode=match.get("mode").getAsString();
        training=mode.equals("training");
        bestOf=training?1:plugin.items.seconds("best_of");
        for(GameMap.Bed bed:map.beds)beds.add(new BedState(bed));
        JsonArray rosters=match.getAsJsonArray("teams");
        for(int side=0;side<2;side++)for(JsonElement e:rosters.get(side).getAsJsonArray()) {
            UUID id=UUID.fromString(e.getAsString());sides.put(id,side);stats.put(id,new int[3]);
        }
        guard=new AntiCheat(plugin,this);
    }
    private Location spawn(int side){return map.spawn(plugin.world,side);}
    private String key(Block b){return b.getX()+":"+b.getY()+":"+b.getZ();}
    private Block block(String key){String[] c=key.split(":");return plugin.world.getBlockAt(Integer.parseInt(c[0]),Integer.parseInt(c[1]),Integer.parseInt(c[2]));}
    private double pvp(String key){return plugin.config.getAsJsonObject("pvp").get(key).getAsDouble();}
    private double pvp(String key,double fallback){return plugin.config.getAsJsonObject("pvp").has(key)?pvp(key):fallback;}
    String mode(){return mode;}
    boolean training(){return training;}
    int side(Player p){Integer side=sides.get(p.getUniqueId());return side==null?0:side;}
    private boolean rule(String key){return plugin.items.enabled(key);}
    private int value(String key){return plugin.items.seconds(key);}
    private BedState state(GameMap.Bed node){for(BedState b:beds)if(b.node==node)return b;return null;}
    private long activeBeds(int side){return beds.stream().filter(b->b.active&&b.node.main()&&b.owner==side).count();}
    private boolean member(UUID id){return sides.containsKey(id)&&!forfeited.contains(id);}
    private Location mid(){return new Location(plugin.world,map.borderX,spawn(0).getY()+12,map.borderZ,0,60);}
    /** Only surviving beds on the initial team islands permit respawning. */
    private Location respawnPoint(int side) {
        return beds.stream().filter(b->b.active&&b.node.main()&&b.owner==side)
            .min(Comparator.comparingDouble(b->GameMap.location(plugin.world,b.node.spawn).distanceSquared(spawn(side))))
            .map(b->GameMap.location(plugin.world,b.node.spawn)).orElse(null);
    }
    boolean playing(Player p){return state.equals("running")&&sides.containsKey(p.getUniqueId())&&!eliminated.contains(p.getUniqueId())&&p.getGameMode()==GameMode.SURVIVAL;}
    private boolean shielded(Player p){Long until=protectedUntil.get(p.getUniqueId());return until!=null&&System.currentTimeMillis()<until;}
    private String colored(UUID id){String color=Text.sideColor(sides.containsKey(id)?sides.get(id):0);return "<"+color+">"+name(id)+"</"+color+">";}
    private String name(UUID id){Player p=Bukkit.getPlayer(id);if(p!=null)return p.getName();String name=Bukkit.getOfflinePlayer(id).getName();return name!=null?name:"?";}
    private void broadcast(String text){for(Player p:Bukkit.getOnlinePlayers())Text.send(p,text);}
    private void everyone(Sound sound,float pitch){for(Player p:Bukkit.getOnlinePlayers())Text.sound(p,sound,pitch);}
    private static int now(){return MinecraftServer.currentTick;}

    void build() {
        Layout.generate(plugin.world,map);
        plugin.world.getWorldBorder().setCenter(map.borderX,map.borderZ);plugin.world.getWorldBorder().setSize(map.borderSize);
        Location start=spawn(0);plugin.world.setSpawnLocation(start.getBlockX(),start.getBlockY(),start.getBlockZ());
        for(Entity entity:plugin.world.getEntities())if(stray(entity))entity.remove();
        if(!training)for(GameMap.Npc npc:map.npcs)spawnNpc(npc);
        board=Bukkit.getScoreboardManager().getNewScoreboard();
        for(int side=0;side<2;side++) {
            teams[side]=board.registerNewTeam(side+(side==0?"orange":"rose"));
            teams[side].setPrefix(Text.legacy(side==0?"<gold>[O] ":"<light_purple>[R] ")); // The name tag takes the prefix color.
            teams[side].setAllowFriendlyFire(false);
        }
        sidebar=new Sidebar(board,training?"<red><bold>ENTRAÎNEMENT TNT</bold></red>":"<gold><bold>RUSH MDT</bold></gold>"+(rounds()?" <dark_gray>•</dark_gray> <yellow>BO"+bestOf:""));
        Bukkit.getScheduler().runTaskTimer(plugin,this::tick,20,20);
        Bukkit.getScheduler().runTaskTimer(plugin,this::generators,5,5);
        Bukkit.getScheduler().runTaskTimer(plugin,this::anchorNpcs,5,5);
        Bukkit.getScheduler().runTaskTimer(plugin,this::tntCountdowns,1,1);
        Bukkit.getPluginManager().registerEvents(guard,plugin);guard.start();
        // A saved map carries its beds as blocks: report them so a broken map is visible in the logs,
        // then place each bed again.
        List<Boolean> bedBlocks=new ArrayList<>();
        for(BedState b:beds){bedBlocks.add(map.bedOf(map.foot(plugin.world,b.node))==b.node);placeBed(b);}
        if(bedBlocks.contains(false))plugin.getLogger().warning("Map "+map.name+" : lit introuvable "+bedBlocks);
        plugin.event("arena_created",RushPlugin.fields("players",sides.size(),"map",map.name,"beds",bedBlocks,"npcs",npcEntities.size(),"pvp",plugin.config.getAsJsonObject("pvp"),"rules",plugin.items.rules,"shop_offers",plugin.items.offers.size()),false);
    }
    /** Removes this arena's villagers and labels before the final save. */
    void disable() {
        guard.summary();
        for(Entity entity:npcHomes.keySet())entity.remove();
        for(ArmorStand label:tntLabels.values())label.remove();
        npcHomes.clear();tntLabels.clear();
    }
    /** A villager or armor stand that this arena did not spawn: left in the map files, never part of a game. */
    private boolean stray(Entity entity) {
        return (entity instanceof Villager||entity instanceof ArmorStand)&&!npcEntities.containsKey(entity.getUniqueId())&&!tntLabels.containsValue(entity);
    }
    @EventHandler public void chunkLoad(ChunkLoadEvent e) {
        if(!e.getWorld().equals(plugin.world))return;
        for(Entity entity:e.getChunk().getEntities())if(stray(entity))entity.remove();
    }
    private static long chunkKey(int x,int z){return ((long)x<<32)^(z&0xffffffffL);}
    @EventHandler public void chunkUnload(ChunkUnloadEvent e) {
        if(e.getWorld().equals(plugin.world)&&npcChunks.contains(chunkKey(e.getChunk().getX(),e.getChunk().getZ())))e.setCancelled(true);
    }
    private void spawnNpc(GameMap.Npc npc) {
        Location at=new Location(plugin.world,npc.x,npc.y,npc.z,(float)npc.yaw,0); // May stand half inside a block.
        plugin.world.loadChunk(at.getBlockX()>>4,at.getBlockZ()>>4);
        npcChunks.add(chunkKey(at.getBlockX()>>4,at.getBlockZ()>>4));
        Villager v=npc(at,npc.shop,"<yellow><bold>"+GameMap.shopLabel(npc.shop)+"</bold></yellow>");
        v.setInvulnerable(true);
        npcEntities.put(v.getUniqueId(),npc);npcHomes.put(v,at);
    }
    /** A shop villager: no AI, silent, not pushed by players, facing the spot's yaw. */
    static Villager npc(Location at,String shop,String name) {
        Villager v=at.getWorld().spawn(at,Villager.class);
        v.setAI(false);v.setSilent(true);v.setCollidable(false);
        v.setProfession(profession(shop));
        v.setCustomName(Text.legacy(name));v.setCustomNameVisible(true);
        ((CraftLivingEntity)v).getHandle().h(at.getYaw());((CraftLivingEntity)v).getHandle().i(at.getYaw()); // Head and body: 1.9 spawns the head facing south.
        return v;
    }
    static Villager.Profession profession(String shop) {
        switch(shop) {
            case "blocs": return Villager.Profession.FARMER;
            case "armes": return Villager.Profession.BLACKSMITH;
            case "armures": return Villager.Profession.LIBRARIAN;
            case "equipement": return Villager.Profession.BUTCHER;
            default: return Villager.Profession.PRIEST;
        }
    }
    private void anchorNpcs() {
        for(Map.Entry<Entity,Location> entry:npcHomes.entrySet()) {
            Entity v=entry.getKey();Location home=entry.getValue();
            if(v.isValid()&&v.getLocation().distanceSquared(home)>0.0025){v.teleport(home);v.setVelocity(new Vector());}
        }
    }

    // ------------------------------------------------------------------ clock
    private void tick() {
        seconds++;
        if(state.equals("waiting")||state.equals("countdown")) {
            boolean full=sides.keySet().stream().filter(this::member).allMatch(id->Bukkit.getPlayer(id)!=null);
            if(full) {
                state="countdown";
                if(countdown--<=0) {
                    state="running";
                    for(UUID id:sides.keySet()) {if(!member(id))continue;Player p=Bukkit.getPlayer(id);p.setGameMode(GameMode.SURVIVAL);equip(p);
                        if(training)Text.title(p,"<red><bold>Entraînement TNT","<gray>TNT illimitée • aucun dégât",0,30,10);
                        else Text.title(p,rounds()?"<green><bold>Manche "+round:"<green><bold>C’est parti !","<gray>Protège les lits de départ de ton équipe",0,30,10);
                        Text.sound(p,Sound.ENTITY_PLAYER_LEVELUP,1f);}
                    if(training)broadcast("<red><bold>Entraînement TNT !</bold></red> <gray>Pose une TNT, allume-la et place-toi contre elle, en regardant où tu veux aller. "
                        +"Chaque saut est mesuré. La plume te ramène au dernier décollage (le vide aussi), l’horloge remet la carte à zéro.</gray>");
                    else broadcast((rounds()?"<green><bold>Manche "+round+" !</bold></green>":"<green><bold>La partie commence !</bold></green>")+" <gray>Chaque lit détruit donne +"+value("heart_bonus")/2+" cœurs à ton équipe (maximum +"+value("heart_bonus_cap")/2+"). Boutique : clic droit sur un PNJ.</gray>");
                    plugin.event(round==1?"game_started":"round_started",RushPlugin.fields("round",round),false);
                    checkWin();
                } else for(Player p:Bukkit.getOnlinePlayers()){
                    String color=countdown>=3?"green":countdown>=1?"yellow":"red";
                    Text.title(p,"<"+color+"><bold>"+(countdown+1),"<gray>Préparez-vous",0,25,0);Text.sound(p,Sound.BLOCK_NOTE_PLING,0.8f+0.2f*(5-countdown));
                }
            } else {state="waiting";countdown=5;}
            if(round==1&&seconds>JOIN_TIMEOUT)abort("roster_join_timeout");
        } else if(state.equals("running")&&training) {
            elapsed++;
            for(Player p:Bukkit.getOnlinePlayers())if(playing(p))refill(p);
            if(elapsed>=timeLimit)abort("training_time_limit");
        } else if(state.equals("running")) {
            elapsed++;
            updateTrackers();
            if(elapsed==suddenDeath-60)broadcast("<yellow>⚠ Mort subite dans 1 minute :</yellow> <gray>les lits seront détruits.</gray>");
            if(elapsed==suddenDeath){beds.forEach(this::removeBed);plugin.event("sudden_death",RushPlugin.fields(),false);broadcast("<red><bold>Mort subite !</bold></red> <gray>Les lits sont détruits.</gray>");
                for(Player p:Bukkit.getOnlinePlayers())Text.title(p,"<red><bold>MORT SUBITE","<gray>Plus aucune réapparition",5,40,10);everyone(Sound.ENTITY_ENDERDRAGON_GROWL,1f);}
            if(elapsed>=timeLimit)abort("draw_time_limit");
            if(elapsed%30==0)plugin.event("performance",RushPlugin.fields("tps",Bukkit.getTPS()[0],"players",Bukkit.getOnlinePlayers().size()),true);
        } else if(state.equals("round_end")&&--roundEnd<=0)resetRound();
        else if(state.equals("finished")){if(postGame>0)postGame--;if(seconds%5==0&&!sending)submit();}
        hud();
    }
    /** Every 5 ticks: each generator keeps its own period (half a second is possible). */
    private void generators() {
        if(!state.equals("running")||training)return;
        generatorTicks+=5;
        for(GameMap.Gen gen:map.generators) {
            Map<String,Integer> counters=genTicks.computeIfAbsent(gen,g->new HashMap<>());
            for(String type:map.resources(gen)) { // Diamonds only on spawn islands.
                int ticks=counters.merge(type,5,Integer::sum);
                int period=Math.max(5,plugin.items.period(type)*20);
                int first=type.equals("diamant")?value("diamond_first_spawn_seconds")*20:period;
                if(RushRules.generatorDue(ticks,first,period))resource(new Location(plugin.world,gen.x,gen.y,gen.z),GameMap.generatorItem(type));
            }
        }
    }
    private void resource(Location loc,Material type) {
        int count=0;
        for(Entity e:plugin.world.getNearbyEntities(loc,2,2,2))if(e instanceof Item&&((Item)e).getItemStack().getType()==type)count+=((Item)e).getItemStack().getAmount();
        if(count<plugin.items.seconds("generator_cap")){
            Item drop=plugin.world.dropItem(loc,RushItems.named(new ItemStack(type)));drop.setVelocity(new Vector());
            plugin.event("resource_spawn",RushPlugin.fields("material",type.name(),"elapsed_seconds",generatorTicks/20.0,"at",Arrays.asList(loc.getX(),loc.getY(),loc.getZ())),true);
        }
    }
    private void expire(Item item){Bukkit.getScheduler().runTaskLater(plugin,()->{if(item.isValid()){plugin.event("item_expired",RushPlugin.fields("material",item.getItemStack().getType().name(),"amount",item.getItemStack().getAmount()),true);item.remove();}},plugin.items.seconds("item_despawn_seconds")*20L);}
    /** Broken blocks drop under the same name as bought ones; every dropped item expires. */
    @EventHandler public void itemSpawn(ItemSpawnEvent e){Item item=e.getEntity();item.setItemStack(RushItems.named(item.getItemStack()));expire(item);}
    private void updateTrackers(){
        for(Player p:Bukkit.getOnlinePlayers())if(playing(p)&&(plugin.items.id(p.getInventory().getItemInMainHand()).equals("tracker")||plugin.items.id(p.getInventory().getItemInOffHand()).equals("tracker"))){
            Player target=Bukkit.getOnlinePlayers().stream().filter(q->playing(q)&&side(q)!=side(p)).min(Comparator.comparingDouble(q->q.getLocation().distanceSquared(p.getLocation()))).orElse(null);
            if(target==null){Text.actionBar(p,"<gray>Aucun adversaire vivant");continue;}
            p.setCompassTarget(target.getLocation());Text.actionBar(p,"<gold>Traqueur</gold> <gray>→</gray> "+colored(target.getUniqueId())+" <white>"+(int)p.getLocation().distance(target.getLocation())+" m");
        }
    }

    // ------------------------------------------------------------------ HUD
    private int alive(int side){return (int)sides.entrySet().stream().filter(e->e.getValue()==side&&!eliminated.contains(e.getKey())&&Bukkit.getPlayer(e.getKey())!=null).count();}
    private static String blocks(double distance){return String.format(Locale.FRANCE,"%.1f",distance);}
    /** Training: time left and each player's best jump. */
    private void trainingHud() {
        List<String> lines=new ArrayList<>();
        if(state.equals("running"))lines.add("<gray>Temps restant : <white>"+Text.clock(timeLimit-elapsed));
        else if(state.equals("countdown"))lines.add("<gray>Départ dans <yellow>"+(countdown+1)+" s");
        else if(state.equals("waiting"))lines.add("<gray>Joueurs : <yellow>"+sides.keySet().stream().filter(id->Bukkit.getPlayer(id)!=null).count()+"/"+sides.size());
        else lines.add("<gray>Entraînement terminé");
        lines.add("");
        lines.add("<gold>Meilleurs sauts");
        for(UUID id:sides.keySet())if(Bukkit.getPlayer(id)!=null)
            lines.add("<white>"+name(id)+" <gray>: <yellow>"+(bestJumps.containsKey(id)?blocks(bestJumps.get(id))+" blocs":"—"));
        lines.add("");
        lines.add("<gray>Plume : <white>retour au décollage");
        lines.add("<gray>Horloge : <white>carte à zéro");
        sidebar.update(lines);
        for(Player p:Bukkit.getOnlinePlayers()) {
            if(!sides.containsKey(p.getUniqueId()))continue;
            Double best=bestJumps.get(p.getUniqueId());
            p.setPlayerListName(Text.legacy("<gold>"+p.getName()));
            p.setPlayerListHeaderFooter(Text.mm("\n<red><bold>ENTRAÎNEMENT TNT</bold></red> <dark_gray>•</dark_gray> <white>"+map.name+"</white>\n"),
                Text.mm("\n<gray>Record :</gray> <yellow>"+(best==null?"—":blocks(best)+" blocs")+"</yellow>\n<gray>Ping :</gray> <white>"+RushPlugin.ping(p)+" ms</white>\n"));
        }
    }
    private void hud() {
        if(sidebar==null)return;
        if(training){trainingHud();return;}
        List<String> lines=new ArrayList<>();
        if(rounds())lines.add("<gray>Manche : <white>"+round+"/"+bestOf+"</white> <gray>(<light_purple>"+roundWins[1]+"</light_purple> - <gold>"+roundWins[0]+"</gold>)");
        if(state.equals("running"))lines.add("<gray>Temps : <white>"+Text.clock(elapsed));
        else if(state.equals("countdown"))lines.add("<gray>Départ dans <yellow>"+(countdown+1)+" s");
        else if(state.equals("waiting"))lines.add("<gray>Joueurs : <yellow>"+sides.keySet().stream().filter(id->Bukkit.getPlayer(id)!=null).count()+"/"+sides.size());
        else if(state.equals("round_end"))lines.add("<gray>Manche suivante dans <yellow>"+roundEnd+" s");
        else if(state.equals("finished")&&abortReason==null)lines.add("<gray>Retour au spawn dans <yellow>"+Text.clock(postGame));
        else lines.add("<gray>Partie terminée");
        for(int side:new int[]{1,0}) {
            int team=side;StringBuilder mains=new StringBuilder();
            beds.stream().filter(b->b.node.main()&&b.node.owner==team).forEach(b->mains.append(b.active?"<green>[✔]":"<red>[✘]"));
            lines.add("");
            lines.add("<"+Text.sideColor(side)+">"+(side==0?"Orange":"Rose")+"</"+Text.sideColor(side)+"> : "+mains+" <gray>| Détruits : <white>"+destroyedBeds[side]);
            lines.add("<gray>  Vie max : <white>"+(int)(maxHealth[side]/2)+"❤</white> <gray>("+alive(side)+" vivants)");
        }
        lines.add("");
        int tnt=value("max_tnt_per_team");
        lines.add("<gray>Règles : <white>"+(tnt>0?tnt+" TNT":"TNT libre")+"</white> <gray>|</gray> <white>"+(rule("allow_obsidian")?"Obsi":"No Obsi")
            +(rule("allow_intermediate_beds")?"":"</white> <gray>|</gray> <white>No lit inter"));
        if(state.equals("running")&&elapsed>=suddenDeath-300)lines.add(elapsed<suddenDeath?"<gray>Mort subite : <yellow>"+Text.clock(suddenDeath-elapsed):"<red>Mort subite active");
        sidebar.update(lines);
        for(Player p:Bukkit.getOnlinePlayers()) {
            Integer side=sides.get(p.getUniqueId());if(side==null)continue;
            int[] s=stats.get(p.getUniqueId());boolean out=eliminated.contains(p.getUniqueId());
            p.setPlayerListName(Text.legacy((out?"<dark_gray><st>":"<"+Text.sideColor(side)+">")+p.getName()+(out?"</st></dark_gray>":"</"+Text.sideColor(side)+">")+" <gray>"+s[0]+"⚔"));
            p.setPlayerListHeaderFooter(Text.mm("\n<gold><bold>RUSH MDT</bold></gold> <yellow>"+mode+(rounds()?" BO"+bestOf:"")+"</yellow> <dark_gray>•</dark_gray> <white>"+map.name+"</white>\n"),
                Text.mm("\n<gray>Kills :</gray> <yellow>"+s[0]+"</yellow> <dark_gray>|</dark_gray> <gray>Morts :</gray> <red>"+s[1]+"</red> <dark_gray>|</dark_gray> <gray>Lits :</gray> <aqua>"+s[2]
                    +"</aqua>\n<gray>Ping :</gray> <white>"+RushPlugin.ping(p)+" ms</white>\n"));
        }
    }

    private void equip(Player p) {
        p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);
        plugin.items.equipStarter(p,side(p),spawned.add(p.getUniqueId()));
        for(org.bukkit.potion.PotionEffect effect:p.getActivePotionEffects())p.removePotionEffect(effect.getType());
        ((CraftPlayer)p).getHandle().setAbsorptionHearts(0);
        p.setMaxHealth(maxHealth[side(p)]);p.setHealth(maxHealth[side(p)]);p.setFireTicks(0);p.setFallDistance(0);plugin.combat(p);
        pearls.remove(p.getUniqueId());
        if(training)trainingKit(p);
        protectedUntil.put(p.getUniqueId(),System.currentTimeMillis()+plugin.items.seconds("spawn_protection_seconds")*1000L);
        plugin.event("player_equipped",RushPlugin.fields("player",p.getUniqueId().toString(),"side",side(p)),true);
    }
    /** Training kit on top of the starter one (same armor, so the same jumps): TNT, lighter, blocks and the tools. */
    private void trainingKit(Player p) {
        ItemStack pickaxe=p.getInventory().getItem(0);
        if(pickaxe!=null&&pickaxe.getType()==Material.STONE_PICKAXE){ItemMeta meta=pickaxe.getItemMeta();meta.spigot().setUnbreakable(true);pickaxe.setItemMeta(meta);pickaxe.setDurability((short)0);}
        p.getInventory().setItem(1,RushItems.named(new ItemStack(Material.SANDSTONE,TRAINING_STACK,(short)2)));
        p.getInventory().setItem(2,RushItems.named(new ItemStack(Material.TNT,TRAINING_STACK)));
        ItemStack lighter=RushItems.named(new ItemStack(Material.FLINT_AND_STEEL));
        ItemMeta meta=lighter.getItemMeta();meta.spigot().setUnbreakable(true);lighter.setItemMeta(meta);
        p.getInventory().setItem(3,lighter);
        p.getInventory().setItem(6,trainingTool(Material.FEATHER,"<aqua><bold>Retour au décollage</bold></aqua> <gray>(clic droit)","back"));
        p.getInventory().setItem(7,trainingTool(Material.WATCH,"<yellow><bold>Remettre la carte à zéro</bold></yellow> <gray>(clic droit)","reset"));
        p.getInventory().setItem(8,RushItems.leaveItem());
        p.getInventory().setHeldItemSlot(2);
    }
    private static ItemStack trainingTool(Material material,String name,String action) {
        ItemStack stack=new ItemStack(material);ItemMeta meta=stack.getItemMeta();meta.setDisplayName(Text.item(name));stack.setItemMeta(meta);
        return RushItems.tag(RushItems.tag(stack,"training",action),"starter","1");  // Starter: never dropped.
    }
    /** Training: TNT and blocks back to a full stack (each second). */
    private void refill(Player p) {
        for(ItemStack stack:new ItemStack[]{new ItemStack(Material.TNT),new ItemStack(Material.SANDSTONE,1,(short)2)}) {
            int missing=TRAINING_STACK-RushItems.amount(p,stack.getType());
            if(missing>0){stack.setAmount(missing);p.getInventory().addItem(RushItems.named(stack));}
        }
    }
    /** Training: the latest take-off, or the team spawn before any jump. */
    private Location takeoff(Player p){Location at=takeoffs.get(p.getUniqueId());return at!=null?at.clone():spawn(side(p));}
    /** Training: back to the latest take-off, standing still. */
    private void back(Player p) {
        flights.remove(p.getUniqueId());motions.remove(p.getUniqueId());
        p.teleport(takeoff(p));p.setVelocity(new Vector());p.setFallDistance(0);
    }
    /** Training: placed blocks removed, mined ones put back, lit TNT gone, for everyone. */
    private void resetMap(Player by) {
        restoreBlocks();
        for(TNTPrimed tnt:plugin.world.getEntitiesByClass(TNTPrimed.class))tnt.remove();
        broadcast("<yellow>"+by.getName()+"</yellow> <gray>a remis la carte à zéro.</gray>");
    }
    /** Training: a TNT jump starts its measure, or boosts the one in flight. */
    private void takeOff(Player p) {
        Flight flight=flights.get(p.getUniqueId());
        if(flight!=null){flight.boosts++;return;}
        Location start=p.getLocation().clone();
        flights.put(p.getUniqueId(),new Flight(start,now()));takeoffs.put(p.getUniqueId(),start);
    }
    /** Training: the measured jump ends on the first move on the ground, once the blast's velocity has reached the client. */
    @SuppressWarnings("deprecation") // The client's on-ground flag: the landing as the player saw it.
    private void fly(Player p,Location to) {
        Flight flight=flights.get(p.getUniqueId());if(flight==null)return;
        flight.top=Math.max(flight.top,to.getY());
        int ticks=now()-flight.tick;
        if(!p.isOnGround()||ticks<=echo(p)+3)return;
        flights.remove(p.getUniqueId());
        double distance=Math.hypot(to.getX()-flight.start.getX(),to.getZ()-flight.start.getZ());
        Double best=bestJumps.get(p.getUniqueId());
        boolean record=best==null||distance>best;
        if(record)bestJumps.put(p.getUniqueId(),distance);
        Text.chat(p,RushRules.jumpReport(distance,flight.top-flight.start.getY(),ticks,flight.boosts,record&&best!=null));
        if(record&&best!=null)Text.sound(p,Sound.ENTITY_PLAYER_LEVELUP,1.4f);
        plugin.event("training_jump",RushPlugin.fields("player",p.getUniqueId().toString(),"distance",distance,"height",flight.top-flight.start.getY(),"ticks",ticks,"boosts",flight.boosts),false);
    }
    boolean canShop(Player p) {
        if(!playing(p))return false;
        int side=sides.get(p.getUniqueId());
        if(p.getLocation().distanceSquared(spawn(side))<144)return true;
        for(GameMap.Npc npc:map.npcs)if(p.getLocation().distanceSquared(new Location(plugin.world,npc.x,npc.y,npc.z))<36)return true; // Shops serve both teams.
        return false;
    }

    // ------------------------------------------------------------------ connections
    /** Staff spectators are admitted by the orchestrator (async thread: a blocking call is fine here). */
    @EventHandler public void preLogin(AsyncPlayerPreLoginEvent e) {
        UUID id=e.getUniqueId();
        if(sides.containsKey(id))return;
        try {
            JsonObject body=new JsonObject();body.addProperty("instance",plugin.config.get("id").getAsString());body.addProperty("player",id.toString());
            if(plugin.api.postSync("/admission",body).get("spectator").getAsBoolean()){spectators.add(id);return;}
        } catch(Exception ex){plugin.getLogger().warning("Admission spectateur impossible : "+ex);}
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,Text.legacy("<red>Tu n’es pas inscrit à cette partie."));
    }
    @EventHandler public void login(PlayerLoginEvent e) {
        UUID id=e.getPlayer().getUniqueId();
        if(!sides.containsKey(id)&&!spectators.contains(id))e.disallow(PlayerLoginEvent.Result.KICK_OTHER,Text.legacy("<red>Tu n’es pas inscrit à cette partie."));
    }
    private void spectate(Player p) {
        p.setScoreboard(board);p.getInventory().clear();p.setGameMode(GameMode.SPECTATOR);
        p.teleport(mid());
        Text.title(p,"<aqua><bold>Spectateur","<gray>Vanish actif • les joueurs ne te voient pas",10,50,10);
        Text.send(p,"<aqua>Tu observes</aqua> <white>"+plugin.config.get("id").getAsString()+"</white> <gray>("+mode+" • "+map.name+").</gray> "
            +"<click:run_command:'/staff'><hover:show_text:\"<gray>Outils de modération\"><aqua><bold>[Menu staff]</bold></aqua></hover></click> "
            +"<click:run_command:'/rush leave'><hover:show_text:\"<gray>Retour au lobby\"><red><bold>[Quitter]</bold></red></hover></click>");
        Text.chat(p,"  <gray>• Touches numériques (mode spectateur) ou</gray> <white>/goto \\<pseudo></white><gray> : suivre un joueur.</gray>");
        Text.chat(p,"  <gray>•</gray> <white>/invsee</white><gray>,</gray> <white>/freeze</white><gray>,</gray> <white>/kick</white><gray>,</gray> <white>/mute</white><gray>,</gray> <white>/ban</white><gray> fonctionnent ici.</gray>");
        plugin.event("spectator_joined",RushPlugin.fields("player",p.getUniqueId().toString()),false);
    }
    @EventHandler public void join(PlayerJoinEvent e) {
        Player p=e.getPlayer();
        if(spectators.contains(p.getUniqueId())&&!sides.containsKey(p.getUniqueId())){spectate(p);return;}
        if(respawning.contains(p.getUniqueId()))reveal(p); // Left while waiting: the pending respawn still applies.
        for(UUID id:respawning){Player hidden=Bukkit.getPlayer(id);if(hidden!=null)p.hidePlayer(hidden);}
        Integer side=sides.get(p.getUniqueId());if(side==null)return;
        p.setScoreboard(board);teams[side].addEntry(p.getName());
        p.teleport(spawn(side));p.getInventory().clear();
        p.setGameMode(eliminated.contains(p.getUniqueId())?GameMode.SPECTATOR:GameMode.ADVENTURE);
        if(training) {
            Text.title(p,"<red><bold>Entraînement TNT","<gray>Carte <white>"+map.name,10,50,10);
            Text.send(p,"<gray>Entraînement aux sauts TNT : TNT et blocs illimités, aucun dégât, rien de classé. Le lit de ta barre te ramène au lobby.</gray>");
        } else {
            Text.title(p,"<gold><bold>Rush "+mode,"<gray>Carte <white>"+map.name+"</white> • équipe "+Text.side(side),10,50,10);
            Text.send(p,"<gray>Tu joues dans l’équipe</gray> "+Text.side(side)+"<gray>. Protège tes lits de départ et détruis les lits adverses et intermédiaires !</gray>");
        }
        if(state.equals("running")&&!eliminated.contains(p.getUniqueId())){p.setGameMode(GameMode.SURVIVAL);equip(p);}
        if(state.equals("finished"))afterGame(p);
        hud();
    }
    /** Between the first start and the end, leaving is a forfeit (also between rounds). */
    private boolean inMatch(){return state.equals("running")||state.equals("round_end")||(state.equals("countdown")&&round>1);}
    @EventHandler public void quit(PlayerQuitEvent e){motions.remove(e.getPlayer().getUniqueId());knocks.remove(e.getPlayer().getUniqueId());
        flights.remove(e.getPlayer().getUniqueId());
        // Training ends once nobody is left: on the next tick, when the player is gone.
        if(training){Bukkit.getScheduler().runTask(plugin,()->{if(!state.equals("finished")&&sides.keySet().stream().noneMatch(id->Bukkit.getPlayer(id)!=null))abort("training_left");});return;}
        if(inMatch()&&sides.containsKey(e.getPlayer().getUniqueId())&&!eliminated.contains(e.getPlayer().getUniqueId())){
            broadcast(colored(e.getPlayer().getUniqueId())+" <gray>a quitté la partie</gray> <dark_red>(abandon)</dark_red>");forfeit(e.getPlayer());}}
    void forfeit(Player p) {
        if(!inMatch()||training)return;
        forfeited.add(p.getUniqueId());
        if(eliminated.add(p.getUniqueId())){plugin.event("player_forfeit",RushPlugin.fields("player",p.getUniqueId().toString()),false);checkWin();}
    }
    @EventHandler public void move(PlayerMoveEvent e) {
        Player p=e.getPlayer();if(!sides.containsKey(p.getUniqueId()))return;
        if(state.equals("waiting")||state.equals("countdown")||respawning.contains(p.getUniqueId())) {
            // Before the start and while waiting to respawn: the player may look around but not move.
            Location from=e.getFrom(),to=e.getTo();
            if(from.getX()!=to.getX()||from.getY()!=to.getY()||from.getZ()!=to.getZ())e.setTo(from.clone().setDirection(to.getDirection()));
        } else if(state.equals("finished")&&e.getTo().getY()<Math.min(map.voidY,0)){e.setTo(spawn(sides.get(p.getUniqueId())));
        } else if(training&&playing(p)) {
            // Below the lowest buildable block nothing can save a jump: straight back to its take-off.
            if(e.getTo().getY()<map.minY-TRAINING_VOID_MARGIN){
                flights.remove(p.getUniqueId());motions.remove(p.getUniqueId());
                e.setTo(takeoff(p));p.setFallDistance(0);
                Bukkit.getScheduler().runTask(plugin,()->p.setVelocity(new Vector()));
                Text.actionBar(p,"<gray>Raté : retour au décollage");
            } else fly(p,e.getTo());
        // Not once dead: a dead player still sends moves until its respawn, and each setHealth(0) is another death.
        } else if(playing(p)&&!p.isDead()&&e.getTo().getY()<Math.min(map.voidY,0)){fellInVoid.add(p.getUniqueId());p.setHealth(0);}
    }

    // ------------------------------------------------------------------ world rules
    @EventHandler public void interact(PlayerInteractEntityEvent e) {
        GameMap.Npc npc=npcEntities.get(e.getRightClicked().getUniqueId());
        if(npc==null)return;
        e.setCancelled(true);Player p=e.getPlayer();
        if(e.getHand()==EquipmentSlot.OFF_HAND||!playing(p))return; // 1.9 repeats the click for the off hand.
        if(npc.shop.equals("tout"))plugin.menus.shop(p);else plugin.menus.category(p,npc.shop,false);
    }
    @EventHandler public void protectNpc(EntityDamageEvent e){if(npcEntities.containsKey(e.getEntity().getUniqueId()))e.setCancelled(true);}
    @EventHandler public void interact(PlayerInteractEvent e) {
        Player p=e.getPlayer();
        if(plugin.moderation.isFrozen(p))return;
        if(plugin.items.id(e.getItem()).equals("fall_shield")){e.setUseItemInHand(Event.Result.DENY);return;}
        String tool=RushItems.tag(e.getItem(),"training");
        if(tool!=null){
            e.setCancelled(true);
            if(training&&playing(p)&&e.getAction()!=Action.PHYSICAL){if(tool.equals("back"))back(p);else resetMap(p);}
            return;
        }
        String endAction=RushItems.endAction(e.getItem());
        if(endAction!=null){e.setCancelled(true);if(e.getAction()!=Action.PHYSICAL)p.performCommand("rush "+endAction);return;}
        boolean right=e.getAction()==Action.RIGHT_CLICK_AIR||e.getAction()==Action.RIGHT_CLICK_BLOCK;
        Material held=e.getItem()==null?Material.AIR:e.getItem().getType();
        if(right&&held==Material.ENDER_PEARL&&sides.containsKey(p.getUniqueId())) {
            // Refused before the throw: a cancelled launch would still consume the pearl in 1.9.
            int max=value("max_pearls_per_life");
            if(pearls.getOrDefault(p.getUniqueId(),0)>=max){e.setUseItemInHand(Event.Result.DENY);plugin.resync(p);Text.actionBar(p,"<red>"+(max==0?"Perles interdites":max+" perle(s) par vie"));return;}
        }
        Block clicked=e.getClickedBlock();
        if(e.getAction()==Action.RIGHT_CLICK_BLOCK&&clicked!=null&&clicked.getType()==Material.TNT) {
            plugin.event("tnt_interact",RushPlugin.fields("player",p.getUniqueId().toString(),"item",held.name(),"block",key(clicked),"use_block",e.useInteractedBlock().name(),"playing",playing(p)),true);
            boolean lighter=held==Material.FLINT_AND_STEEL||held==Material.FIREBALL;
            // Out of reach or behind a wall: refused without a word.
            if(lighter&&playing(p)&&!guard.ignite(p,clicked,e.getBlockFace())){e.setCancelled(true);return;}
            if(lighter&&!mayIgnite(p)){e.setCancelled(true);return;}
        }
        if(e.getAction()==Action.RIGHT_CLICK_BLOCK&&clicked!=null&&clicked.getType()==Material.BED_BLOCK){
            // The bed itself is never used. 1.9 then places the held block against it, once the item use is allowed.
            e.setUseInteractedBlock(Event.Result.DENY);
            if(playing(p)&&e.getItem()!=null&&held.isBlock())e.setUseItemInHand(Event.Result.ALLOW);
            plugin.event("bed_interact",RushPlugin.fields("action",e.getAction().name(),"item",held.name(),"hand",String.valueOf(e.getHand()),"sneaking",p.isSneaking(),"use_block",e.useInteractedBlock().name(),"use_item",e.useItemInHand().name()),true);
        }
    }
    /** Anti-spam: an ignition is refused while the team already has max_tnt_per_team lit TNT. */
    private boolean mayIgnite(Player p) {
        int max=value("max_tnt_per_team");
        if(max<=0||!sides.containsKey(p.getUniqueId()))return true;
        int team=side(p);
        long lit=plugin.world.getEntitiesByClass(TNTPrimed.class).stream()
            .filter(t->t.getSource() instanceof Player&&sides.containsKey(t.getSource().getUniqueId())&&sides.get(t.getSource().getUniqueId())==team).count();
        if(lit<max)return true;
        Text.actionBar(p,"<red>Limite : "+max+" TNT allumées par équipe");
        return false;
    }
    @EventHandler public void drop(PlayerDropItemEvent e){if(plugin.items.starter(e.getItemDrop().getItemStack())||state.equals("finished"))e.setCancelled(true);}
    @EventHandler(ignoreCancelled=true) public void pickup(PlayerPickupItemEvent e){
        if(respawning.contains(e.getPlayer().getUniqueId())||state.equals("finished"))e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled=true) public void storeStarter(InventoryClickEvent e){
        if(e.getView().getTopInventory().getType()!=InventoryType.CRAFTING&&(plugin.items.starter(e.getCurrentItem())||plugin.items.starter(e.getCursor())))e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled=true) public void dragStarter(InventoryDragEvent e){
        if(e.getView().getTopInventory().getType()!=InventoryType.CRAFTING&&plugin.items.starter(e.getOldCursor())&&e.getRawSlots().stream().anyMatch(s->s<e.getView().getTopInventory().getSize()))e.setCancelled(true);
    }
    @EventHandler public void place(BlockPlaceEvent e) {
        Block b=e.getBlock();Player p=e.getPlayer();
        if(!playing(p)){e.setCancelled(true);return;}
        if(b.getY()>map.maxY||b.getY()<map.minY){e.setCancelled(true);Text.actionBar(p,"<red>Limite de construction ("+map.minY+" à "+map.maxY+")");return;}
        if(map.betweenSpawns(b.getX()+0.5,b.getZ()+0.5)){e.setCancelled(true);Text.actionBar(p,"<red>Zone interdite : pas de pont direct entre les deux spawns");return;}
        // The two blocks right above a spawn bed stay free (the respawn spot).
        GameMap.Bed under=map.bedOf(b.getRelative(BlockFace.DOWN));
        if(under==null)under=map.bedOf(b.getRelative(BlockFace.DOWN,2));
        if(under!=null&&under.main()){e.setCancelled(true);Text.actionBar(p,"<red>Impossible de poser un bloc sur un lit de spawn");return;}
        // Out of reach, behind a wall or against a face the player cannot see: refused without a word.
        if(!e.isCancelled()&&!guard.place(p,e.getBlockAgainst(),b)){e.setCancelled(true);return;}
        placed.add(key(b));
    }
    @EventHandler(priority=EventPriority.MONITOR) public void placeLog(BlockPlaceEvent e){plugin.event("block_place",RushPlugin.fields("player",e.getPlayer().getUniqueId().toString(),"block",key(e.getBlock()),"material",e.getBlock().getType().name(),"cancelled",e.isCancelled(),"reach",guard.lastReach(e.getPlayer())),true);}
    /** Map blocks players may mine: smooth sandstone, end stone and dark oak fences. */
    @SuppressWarnings("deprecation")
    private static boolean mineable(Block b) {
        return b.getType()==Material.ENDER_STONE||b.getType()==Material.DARK_OAK_FENCE||(b.getType()==Material.SANDSTONE&&b.getData()==2);
    }
    @SuppressWarnings("deprecation")
    private void remember(Block b){if(!mined.containsKey(key(b)))mined.put(key(b),new int[]{b.getTypeId(),b.getData()});}
    @EventHandler public void breakBlock(BlockBreakEvent e) {
        Player p=e.getPlayer();Block b=e.getBlock();
        if(!playing(p)){e.setCancelled(true);return;}
        if(map.bedOf(b)!=null){e.setCancelled(true);Text.actionBar(p,"<yellow>Un lit ne se détruit qu’avec une TNT.");return;}
        if(!e.isCancelled()&&!guard.dig(p,b)){e.setCancelled(true);return;}
        if(placed.remove(key(b)))return;
        if(mineable(b)){remember(b);return;}
        e.setCancelled(true);
    }
    private void placeBed(BedState b){Layout.placeBed(map.foot(plugin.world,b.node),b.node.face());}
    private void removeBed(BedState b) {
        if(!b.active)return;
        b.active=false;
        Block foot=map.foot(plugin.world,b.node);foot.getRelative(b.node.face()).setType(Material.AIR,false);foot.setType(Material.AIR,false);
    }
    /** An enemy TNT destroys a bed permanently for this round, including neutral beds. */
    private void hitBed(BedState b,Player p) {
        int team=side(p),previous=b.owner;
        if(!b.active||b.owner==team||(!b.node.main()&&!rule("allow_intermediate_beds")))return;
        stats.get(p.getUniqueId())[2]++;
        destroyedBeds[team]++;
        double previousHealth=maxHealth[team];
        maxHealth[team]=RushRules.healthAfterBed(maxHealth[team],value("heart_bonus"),value("heart_bonus_cap"));
        double gained=maxHealth[team]-previousHealth;
        for(Player mate:Bukkit.getOnlinePlayers())if(playing(mate)&&side(mate)==team){mate.setMaxHealth(maxHealth[team]);mate.setHealth(Math.min(maxHealth[team],mate.getHealth()+gained));}
        String hearts=" <gray>— équipe</gray> "+Text.side(team)+" <gray>à</gray> <red>"+(int)(maxHealth[team]/2)+"❤";
        removeBed(b);
        if(b.node.main()) {
            broadcast("<"+Text.sideColor(previous)+"><bold>Lit de base "+(previous==0?"orange":"rose")+" détruit</bold></"+Text.sideColor(previous)+"> <gray>par</gray> "+colored(p.getUniqueId())+hearts);
        } else {
            broadcast("<gold><bold>Lit intermédiaire détruit</bold></gold> <gray>par</gray> "+colored(p.getUniqueId())+hearts);
        }
        if(destroyedBeds[team]>2&&!b.node.main())extraBedRewards(team,p);
        for(Player viewer:Bukkit.getOnlinePlayers()) {
            Integer s=sides.get(viewer.getUniqueId());
            if(s!=null&&s==previous){Text.title(viewer,"<red><bold>LIT PERDU",activeBeds(previous)==0?"<gray>Plus aucune réapparition !":"<gray>Il te reste "+activeBeds(previous)+" lit(s)",5,50,10);Text.sound(viewer,Sound.ENTITY_WITHER_DEATH,1f);}
            else Text.sound(viewer,Sound.ENTITY_ENDERDRAGON_GROWL,1.2f);
        }
        plugin.event("bed_destroyed",RushPlugin.fields("bed",b.node.id,"bed_type",b.node.type,"side",previous,"team",team,"player",p.getUniqueId().toString(),"max_health",maxHealth[team]),false);
    }
    private void extraBedRewards(int team,Player breaker) {
        JsonObject rewards=plugin.items.rules.getAsJsonObject("extra_bed_rewards");
        if(rewards.entrySet().isEmpty())return;
        // Special drops land on the generators of the team's spawn island(s).
        List<Location> points=map.generators.stream().filter(g->map.spawnTeam(g)==team)
            .map(g->new Location(plugin.world,g.x,g.y,g.z)).collect(Collectors.toList());
        if(points.isEmpty())points.add(spawn(team).add(0,0.5,0));
        for(Map.Entry<String,JsonElement> reward:rewards.entrySet())for(int i=0;i<points.size();i++) {
            int amount=RushRules.rewardShare(reward.getValue().getAsInt(),points.size(),i);
            if(amount==0)continue;
            Item item=plugin.world.dropItem(points.get(i),RushItems.named(Mat.parse(reward.getKey()).stack(amount)));
            item.setVelocity(new Vector());
        }
        broadcast("<gold><bold>BOOM !</bold></gold> <yellow>Lit intermédiaire détruit par "+breaker.getName()+" ! Objets supplémentaires au spawn de l’équipe");
        plugin.event("extra_bed_rewards",RushPlugin.fields("team",team,"player",breaker.getUniqueId().toString(),"beds",destroyedBeds[team],"rewards",rewards),false);
    }
    private void tntCountdowns() {
        Set<UUID> live=new HashSet<>();
        if(state.equals("running"))for(TNTPrimed tnt:plugin.world.getEntitiesByClass(TNTPrimed.class)) {
            UUID id=tnt.getUniqueId();live.add(id);
            Location at=tnt.getLocation().add(0,0.7,0);
            ArmorStand label=tntLabels.get(id);
            if(label==null||!label.isValid()) {
                label=plugin.world.spawn(at,ArmorStand.class);
                label.setVisible(false);label.setMarker(true);label.setGravity(false);label.setInvulnerable(true);label.setCustomNameVisible(true);
                tntLabels.put(id,label);
            }
            label.teleport(at);label.setCustomName(Text.legacy("<red>"+RushRules.fuseLabel(tnt.getFuseTicks())));
        }
        tntLabels.entrySet().removeIf(entry->{if(live.contains(entry.getKey()))return false;entry.getValue().remove();return true;});
    }
    /** Lit TNT falls straight down (vanilla throws it aside); TNT lit by a blast gets a full fuse and keeps its igniter. */
    @EventHandler public void primed(EntityAddToWorldEvent e) {
        if(!(e.getEntity() instanceof TNTPrimed)||!e.getEntity().getWorld().equals(plugin.world))return;
        TNTPrimed tnt=(TNTPrimed)e.getEntity();
        tnt.setVelocity(new Vector(0,tnt.getVelocity().getY(),0));
        // Only a blast lights TNT with less than the vanilla fuse (10 to 29 ticks).
        int fuse=tnt.getFuseTicks(),chain=value("chain_tnt_fuse_seconds")*20;
        boolean blast=fuse<VANILLA_FUSE;
        if(chain>0&&blast)tnt.setFuseTicks(chain);
        Entity source=tnt.getSource();
        plugin.event("tnt_prime",RushPlugin.fields("cause",blast?"EXPLOSION":source instanceof Player?"PLAYER":"OTHER","player",source instanceof Player?source.getUniqueId().toString():"","block",key(tnt.getLocation().getBlock()),"fuse",fuse),true);
    }
    @EventHandler(ignoreCancelled=true) public void pearl(ProjectileLaunchEvent e) {
        if(e.getEntity() instanceof EnderPearl&&e.getEntity().getShooter() instanceof Player)pearls.merge(((Player)e.getEntity().getShooter()).getUniqueId(),1,Integer::sum);
    }
    @EventHandler public void fire(BlockIgniteEvent e){e.setCancelled(true);}
    @EventHandler public void combust(EntityCombustEvent e){e.setCancelled(true);}
    @EventHandler public void burn(BlockBurnEvent e){e.setCancelled(true);}
    @EventHandler public void creature(CreatureSpawnEvent e){if(!(e.getEntity() instanceof Villager)&&!(e.getEntity() instanceof ArmorStand))e.setCancelled(true);}
    @EventHandler public void explode(EntityExplodeEvent e) {
        // Bed blocks are never broken by the blast itself: hitBed decides (ally TNT, rules, destruction).
        Set<BedState> hit=new LinkedHashSet<>();
        e.blockList().removeIf(b->{GameMap.Bed node=map.bedOf(b);if(node==null)return false;hit.add(state(node));return true;});
        TNTPrimed tnt=e.getEntity() instanceof TNTPrimed?(TNTPrimed)e.getEntity():null;
        if(tnt!=null)
            plugin.event("tnt_explode",RushPlugin.fields("at",key(e.getLocation().getBlock()),"source",tnt.getSource()==null?"":tnt.getSource().getUniqueId().toString(),"beds",hit.stream().map(b->b.node.id).collect(Collectors.toList())),true);
        if(state.equals("running")&&!training&&tnt!=null&&tnt.getSource() instanceof Player&&sides.containsKey(tnt.getSource().getUniqueId()))
            for(BedState b:hit)hitBed(b,(Player)tnt.getSource());
        // TNT breaks player blocks and the map's fences (restored with the other mined blocks).
        e.blockList().removeIf(b->{
            if(placed.remove(key(b)))return false;
            if(b.getType()==Material.DARK_OAK_FENCE){remember(b);return false;}
            return true;});
        e.setYield(0);
        if(tnt!=null&&state.equals("running"))launch(tnt,e.getLocation());
    }
    /**
     * TNTFuncraft jump: a player whose hitbox nears the TNT flies where he looks, plus the vanilla push; the others in
     * range only get the push, added to their motion. Blocks still stand during this event and shield as in vanilla.
     * The velocity is sent after the explosion packet, so it replaces the knockback that packet carries.
     */
    private void launch(TNTPrimed tnt,Location center) {
        AxisAlignedBB zone=((CraftEntity)tnt).getHandle().getBoundingBox();
        double reach=pvp("tnt_jump_reach",1.5),divisor=pvp("tnt_jump_divisor",15),vertical=pvp("tnt_vertical");
        for(Player p:Bukkit.getOnlinePlayers()) {
            if(!playing(p)||p.isDead()||p.getWorld()!=center.getWorld())continue;
            double distance=p.getLocation().distance(center);
            if(distance>TntPhysics.RANGE)continue;
            double impact=TntPhysics.impact(distance,exposure(p,center));
            Location eye=p.getEyeLocation();
            TntPhysics.Velocity push=TntPhysics.push(eye.getX()-center.getX(),eye.getY()-center.getY(),eye.getZ()-center.getZ(),impact,blastResistance(p));
            AxisAlignedBB body=((CraftEntity)p).getHandle().getBoundingBox();
            boolean jump=zone.a-reach<body.d&&zone.d+reach>body.a&&zone.b-reach<body.e&&zone.e+reach>body.b&&zone.c-reach<body.f&&zone.f+reach>body.c;
            Vector look=eye.getDirection();
            TntPhysics.Velocity velocity=(jump?TntPhysics.jump(look.getX(),look.getZ(),TntPhysics.legacyDamage(impact,armor(p)),divisor,vertical):motion(p)).plus(push).clamped();
            knocks.remove(p.getUniqueId());
            p.setVelocity(new Vector(velocity.x(),velocity.y(),velocity.z()));
            motions.put(p.getUniqueId(),new Motion(velocity,now(),true));
            if(jump&&training)takeOff(p);
            if(jump){p.setFallDistance(0);plugin.event("tnt_launch",RushPlugin.fields("player",p.getUniqueId().toString(),"velocity",Arrays.asList(velocity.x(),velocity.y(),velocity.z())),true);}
        }
    }
    /** Vanilla exposure of a player to an explosion: the share of his hitbox that sees its center. */
    private static double exposure(Player p,Location center) {
        AxisAlignedBB box=((CraftEntity)p).getHandle().getBoundingBox();
        net.minecraft.server.v1_9_R2.World world=((CraftWorld)center.getWorld()).getHandle();
        Vec3D target=new Vec3D(center.getX(),center.getY(),center.getZ());
        return TntPhysics.seenPercent(box.a,box.b,box.c,box.d,box.e,box.f,(x,y,z)->{
            double dx=center.getX()-x,dy=center.getY()-y,dz=center.getZ()-z;
            return dx*dx+dy*dy+dz*dz<1e-12||world.rayTrace(new Vec3D(x,y,z),target)==null;
        });
    }
    /** Blast Protection's knockback resistance as the modern attribute counts it: 0.15 per level and piece. */
    private static double blastResistance(Player p) {
        double total=0;
        for(ItemStack piece:p.getInventory().getArmorContents())if(piece!=null)total+=0.15*piece.getEnchantmentLevel(Enchantment.PROTECTION_EXPLOSIONS);
        return Math.min(1,total);
    }
    private static double armor(Player p){AttributeInstance instance=p.getAttribute(Attribute.GENERIC_ARMOR);return instance==null?0:instance.getValue();}
    /** Each player's motion from his last move; moves sent before a blast's velocity reached him would erase it. */
    @SuppressWarnings("deprecation") // The client's on-ground flag is the one its own physics used.
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void track(PlayerMoveEvent e) {
        Player p=e.getPlayer();Motion last=motions.get(p.getUniqueId());int tick=now();
        if(last!=null&&last.blast&&tick-last.tick<=echo(p))return;
        Location from=e.getFrom(),to=e.getTo();
        motions.put(p.getUniqueId(),new Motion(TntPhysics.momentum(to.getX()-from.getX(),to.getY()-from.getY(),to.getZ()-from.getZ(),p.isOnGround()),tick,false));
    }
    /** Ticks before a player's moves reflect a velocity sent to him: his round trip plus a margin. */
    private static int echo(Player p){return 2+(RushPlugin.ping(p)+49)/50;}
    /** The motion a push adds to: a recent blast's, gliding until the player's moves catch up, else his last move's. */
    private TntPhysics.Velocity motion(Player p) {
        Motion last=motions.get(p.getUniqueId());
        int age=last==null?Integer.MAX_VALUE:now()-last.tick;
        if(last==null||age>(last.blast?40:3))return TntPhysics.momentum(0,0,0,true);  // Standing still.
        return last.blast?TntPhysics.glide(last.velocity,age):last.velocity;
    }

    // ------------------------------------------------------------------ PvP
    /**
     * 1.9 sweeps every entity near a sword's target for 1 damage, as a plain attack. With the attack speed set so
     * high that every hit is fully charged, a sword's own hit deals at least 4: an attack of exactly 1 is a sweep.
     */
    private static boolean sweep(EntityDamageEvent e) {
        if(e.getCause()!=EntityDamageEvent.DamageCause.ENTITY_ATTACK||!(e instanceof EntityDamageByEntityEvent))return false;
        Entity damager=((EntityDamageByEntityEvent)e).getDamager();
        if(!(damager instanceof Player))return false;
        ItemStack weapon=((Player)damager).getInventory().getItemInMainHand();
        return weapon!=null&&weapon.getType().name().endsWith("_SWORD")&&e.getDamage()==1.0;
    }
    @EventHandler(priority=EventPriority.HIGH) public void damage(EntityDamageEvent e) {
        if(e.getEntity() instanceof Item&&(e.getCause()==EntityDamageEvent.DamageCause.ENTITY_EXPLOSION||e.getCause()==EntityDamageEvent.DamageCause.BLOCK_EXPLOSION)) {
            e.setCancelled(true);
            ItemStack stack=((Item)e.getEntity()).getItemStack();
            plugin.event("item_explosion_protected",RushPlugin.fields("material",stack.getType().name(),"amount",stack.getAmount()),true);
            return;
        }
        if(!(e.getEntity() instanceof Player))return;
        Player p=(Player)e.getEntity();
        // Training: no damage at all. The TNT jump does not need it: launch() sets the velocity itself.
        if(training||!playing(p)||shielded(p)||sweep(e)){e.setCancelled(true);return;}
        if(e.getCause()==EntityDamageEvent.DamageCause.FIRE||e.getCause()==EntityDamageEvent.DamageCause.FIRE_TICK||e.getCause()==EntityDamageEvent.DamageCause.LAVA){e.setCancelled(true);p.setFireTicks(0);return;}
        if(e.getCause()==EntityDamageEvent.DamageCause.FALL){
            if(!plugin.items.enabled("fall_damage"))e.setCancelled(true);
            else {
                // Divided before armor and Feather Falling, which then reduce it once.
                double damage=e.getDamage()/plugin.items.number("fall_damage_divisor");
                if(plugin.items.id(p.getInventory().getItemInMainHand()).equals("fall_shield")||plugin.items.id(p.getInventory().getItemInOffHand()).equals("fall_shield"))damage/=2;
                e.setDamage(damage);
            }
        }
        if(!plugin.items.enabled("tnt_damage")&&(e.getCause()==EntityDamageEvent.DamageCause.ENTITY_EXPLOSION||e.getCause()==EntityDamageEvent.DamageCause.BLOCK_EXPLOSION))e.setCancelled(true);
        else if(e instanceof EntityDamageByEntityEvent&&((EntityDamageByEntityEvent)e).getDamager() instanceof TNTPrimed&&!e.isCancelled())tntDamage(e,p,(TNTPrimed)((EntityDamageByEntityEvent)e).getDamager());
    }
    /**
     * TNT hurts its igniter and his enemies, not his teammates. For an enemy it counts as the igniter's hit: the blast
     * itself, or a fall into the void within 10 seconds, is his kill. Set here, since a fatal blast kills right away.
     */
    private void tntDamage(EntityDamageEvent e,Player p,TNTPrimed tnt) {
        UUID owner=tnt.getSource() instanceof Player&&sides.containsKey(tnt.getSource().getUniqueId())?tnt.getSource().getUniqueId():null;
        boolean other=owner!=null&&!owner.equals(p.getUniqueId());
        if(other&&sides.get(owner).equals(sides.get(p.getUniqueId()))){e.setCancelled(true);return;}
        e.setDamage(e.getDamage()/plugin.items.number("tnt_damage_divisor"));  // Before armor, like the fall.
        if(other){lastAttacker.put(p.getUniqueId(),owner);lastHit.put(p.getUniqueId(),System.currentTimeMillis());}
    }
    @EventHandler(priority=EventPriority.MONITOR) public void damageLog(EntityDamageEvent e) {
        if(e.getEntity() instanceof Player)plugin.event("damage",RushPlugin.fields("player",e.getEntity().getUniqueId().toString(),"cause",e.getCause().name(),"damage",e.getFinalDamage(),"cancelled",e.isCancelled()),true);
    }
    @SuppressWarnings("deprecation") // DamageModifier is the only API that replaces the vanilla armor formula.
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void hit(EntityDamageByEntityEvent e) {
        if(!(e.getEntity() instanceof Player)||!(e.getDamager() instanceof Player))return;
        Player victim=(Player)e.getEntity(),attacker=(Player)e.getDamager();
        if(!playing(attacker)||Objects.equals(sides.get(attacker.getUniqueId()),sides.get(victim.getUniqueId()))||shielded(attacker)){e.setCancelled(true);return;}
        // Fixed legacy-like weapon damage: removes cooldown scaling and 1.9 axe/critical bonuses.
        ItemStack weapon=attacker.getInventory().getItemInMainHand();
        double damage;
        switch(weapon==null?Material.AIR:weapon.getType()) {
            case WOOD_SWORD: case GOLD_SWORD: case IRON_PICKAXE: damage=4;break;
            case STONE_SWORD: case DIAMOND_PICKAXE: damage=5;break;
            case IRON_SWORD: damage=6;break;
            case DIAMOND_SWORD: damage=7;break;
            case WOOD_PICKAXE: case GOLD_PICKAXE: damage=2;break;
            case STONE_PICKAXE: damage=3;break;
            default: damage=1;
        }
        if(weapon!=null)damage+=1.25*weapon.getEnchantmentLevel(Enchantment.DAMAGE_ALL);
        e.setDamage(damage);
        // 1.8 armor: 4 % per armor point, independent of the hit's damage (the 1.9 formula weakens armor against strong hits).
        double armor=Math.min(20,armor(victim));
        if(e.isApplicable(EntityDamageEvent.DamageModifier.ARMOR)) {
            double before=damage+e.getDamage(EntityDamageEvent.DamageModifier.HARD_HAT)+e.getDamage(EntityDamageEvent.DamageModifier.BLOCKING);
            double oldRemaining=before+e.getDamage(EntityDamageEvent.DamageModifier.ARMOR);
            double remaining=Math.max(0,before-damage*armor*0.04);
            e.setDamage(EntityDamageEvent.DamageModifier.ARMOR,remaining-before);
            // Changing one Bukkit modifier does not recalculate subsequent ones. Preserve the
            // protection/resistance factors, but apply them to the corrected legacy armor damage.
            for(EntityDamageEvent.DamageModifier modifier:new EntityDamageEvent.DamageModifier[]{EntityDamageEvent.DamageModifier.RESISTANCE,EntityDamageEvent.DamageModifier.MAGIC}) {
                if(!e.isApplicable(modifier))continue;
                double old=e.getDamage(modifier),adjusted=oldRemaining>0?old*remaining/oldRemaining:0;
                e.setDamage(modifier,adjusted);oldRemaining+=old;remaining=Math.max(0,remaining+adjusted);
            }
            if(e.isApplicable(EntityDamageEvent.DamageModifier.ABSORPTION))e.setDamage(EntityDamageEvent.DamageModifier.ABSORPTION,-Math.min(((CraftPlayer)victim).getHandle().getAbsorptionHearts(),remaining));
        }
        lastAttacker.put(victim.getUniqueId(),attacker.getUniqueId());lastHit.put(victim.getUniqueId(),System.currentTimeMillis());
        Vector delta=victim.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0);
        if(delta.lengthSquared()<0.001)delta=attacker.getLocation().getDirection().setY(0);
        if(delta.lengthSquared()<0.001)delta=new Vector(1,0,0);
        boolean sprint=attacker.isSprinting();
        int enchant=rule("allow_knockback_enchant")&&weapon!=null?weapon.getEnchantmentLevel(Enchantment.KNOCKBACK):0;
        CombatPhysics.Impulse impulse=CombatPhysics.impulse(pvp("knockback_horizontal"),pvp("knockback_vertical"),pvp("knockback_sprint_horizontal"),
            pvp("knockback_sprint_vertical"),pvp("knockback_enchantment_horizontal",0.08),pvp("knockback_max_horizontal",0.48),pvp("knockback_max_vertical",0.32),
            sprint,enchant,victim.isOnGround(),victim.getVelocity().getY());
        Vector velocity=delta.normalize().multiply(impulse.horizontal()).setY(impulse.vertical());
        if(sprint)attacker.setSprinting(false);
        knocks.put(victim.getUniqueId(),new Knock(velocity,now()));
        // Only a real swing reaches: thorns hit back without one.
        double reach=e.getCause()==EntityDamageEvent.DamageCause.ENTITY_ATTACK?guard.hit(attacker,victim):Double.NaN;
        plugin.event("pvp_hit",RushPlugin.fields("attacker",attacker.getUniqueId().toString(),"victim",victim.getUniqueId().toString(),
            "damage",e.getFinalDamage(),"armor",armor,"sprint",sprint,"distance",attacker.getLocation().distance(victim.getLocation()),"attacker_ping",RushPlugin.ping(attacker),"victim_ping",RushPlugin.ping(victim),
            "velocity",Arrays.asList(velocity.getX(),velocity.getY(),velocity.getZ()),"hurt_ticks",victim.getMaximumNoDamageTicks(),"reach",Double.isFinite(reach)?Math.round(reach*1000)/1000.0:null),true);
    }
    /** The hit's velocity packet carries the legacy knockback computed in hit() instead of the vanilla one. */
    @EventHandler(priority=EventPriority.HIGHEST) public void velocity(PlayerVelocityEvent e) {
        Knock knock=knocks.remove(e.getPlayer().getUniqueId());
        if(knock==null||knock.tick!=now()||!playing(e.getPlayer())||e.getPlayer().isDead())return;
        e.setCancelled(false);e.setVelocity(knock.velocity.clone());
        guard.knock(e.getPlayer(),knock.velocity); // Its moves must now show it.
    }

    // ------------------------------------------------------------------ death & respawn
    @EventHandler public void death(PlayerDeathEvent e) {
        Player p=e.getEntity();UUID id=p.getUniqueId();if(!sides.containsKey(id))return;
        // One death per life: Paper fires the event again for any setHealth(0) before the respawn.
        if(!dead.add(id)){e.setDeathMessage(null);e.getDrops().clear();e.setDroppedExp(0);fellInVoid.remove(id);return;}
        // Only the three free leather pieces are excluded; all other equipment drops.
        e.setDeathMessage(null);e.setKeepInventory(false);
        List<ItemStack> loot=new ArrayList<>();
        for(ItemStack drop:e.getDrops())if(drop!=null&&!plugin.items.starter(drop))loot.add(drop.clone());
        e.getDrops().clear();e.setDroppedExp(0);stats.get(id)[1]++;
        // Loot lands on the 3x3 square around the death block, without vanilla's random launch.
        Location feet=p.getLocation();ThreadLocalRandom random=ThreadLocalRandom.current();
        for(ItemStack stack:loot) {
            Location at=feet.getBlock().getLocation().add(0.5+random.nextDouble(-1.2,1.2),0.2,0.5+random.nextDouble(-1.2,1.2));
            plugin.world.dropItem(at,stack).setVelocity(new Vector());
        }
        UUID killer=lastAttacker.remove(id);
        Long hitAt=lastHit.get(id);
        if(killer!=null&&System.currentTimeMillis()-(hitAt==null?0L:hitAt)>=10000)killer=null;
        if(killer!=null)stats.get(killer)[0]++;
        boolean finalKill=activeBeds(sides.get(id))==0;
        if(finalKill){eliminated.add(id);}
        boolean void_=fellInVoid.remove(id);
        String how=killer==null?(void_?"<gray>est tombé dans le vide.</gray>":"<gray>est mort.</gray>")
            :(void_?"<gray>a été poussé dans le vide par</gray> ":"<gray>a été tué par</gray> ")+colored(killer)+"<gray>.</gray>";
        broadcast(colored(id)+" "+how+(finalKill?" <dark_red><bold>ÉLIMINÉ</bold></dark_red>":""));
        if(killer!=null){Player k=Bukkit.getPlayer(killer);if(k!=null){Text.sound(k,finalKill?Sound.ENTITY_PLAYER_LEVELUP:Sound.ENTITY_EXPERIENCE_ORB_PICKUP,1f);Text.actionBar(k,"<green>+1 kill</green> <gray>sur</gray> "+colored(id));}}
        Map<String,Object> death=new HashMap<>(RushPlugin.fields("player",id.toString(),"eliminated",finalKill,"void",void_,"drops",loot.stream().map(i->i.getType().name()+":"+i.getAmount()).collect(Collectors.toList())));
        if(killer!=null)death.put("killer",killer.toString());
        plugin.event("player_death",death,false);
        checkWin();
        // 1.9 has no immediate respawn rule: the death screen is skipped on the next tick.
        Bukkit.getScheduler().runTaskLater(plugin,()->{if(p.isOnline()&&p.isDead())p.spigot().respawn();},1L);
    }
    @EventHandler public void respawn(PlayerRespawnEvent e) {
        Player p=e.getPlayer();if(!sides.containsKey(p.getUniqueId()))return;
        dead.remove(p.getUniqueId());
        Location point=respawnPoint(side(p));
        e.setRespawnLocation(eliminated.contains(p.getUniqueId())||point==null?mid():point);
        // Hidden before the body is sent again, so the others never see it, not even for one tick.
        if(state.equals("running")&&!eliminated.contains(p.getUniqueId())){respawning.add(p.getUniqueId());for(Player other:Bukkit.getOnlinePlayers())if(!other.equals(p))other.hidePlayer(p);}
        Bukkit.getScheduler().runTask(plugin,()-> {
            if(concealed(p)&&(eliminated.contains(p.getUniqueId())||!state.equals("running")))reveal(p);
            if(state.equals("finished")){afterGame(p);return;}
            if(eliminated.contains(p.getUniqueId())){p.setGameMode(GameMode.SPECTATOR);if(state.equals("running"))Text.title(p,"<red><bold>ÉLIMINÉ","<gray>Tu peux observer la fin de la partie",5,60,10);return;}
            if(!state.equals("running")){p.setGameMode(GameMode.SPECTATOR);return;}
            conceal(p);
            int delay=plugin.items.seconds("respawn_seconds");
            for(int s=delay;s>=1;s--){int left=s;Bukkit.getScheduler().runTaskLater(plugin,()->{if(p.isOnline()&&state.equals("running"))Text.title(p,"<red><bold>Mort !","<gray>Réapparition dans <yellow>"+left+"</yellow> s",0,25,0);},(delay-s)*20L);}
            Bukkit.getScheduler().runTaskLater(plugin,()-> {
                if(!p.isOnline()||eliminated.contains(p.getUniqueId())||!state.equals("running"))return;
                Location at=respawnPoint(side(p));
                // Every bed of the team fell during the countdown: this death was the last one.
                if(at==null){reveal(p);eliminated.add(p.getUniqueId());p.setGameMode(GameMode.SPECTATOR);p.teleport(mid());Text.title(p,"<red><bold>ÉLIMINÉ","<gray>Ton équipe n’a plus de lit",5,60,10);checkWin();return;}
                reveal(p);p.teleport(at);p.setGameMode(GameMode.SURVIVAL);equip(p);Text.clearTitle(p);
            },delay*20L);
        });
    }
    boolean concealed(Player p){return respawning.contains(p.getUniqueId());}
    private void conceal(Player p) {
        respawning.add(p.getUniqueId());
        p.setGameMode(GameMode.ADVENTURE);p.setInvulnerable(true);p.setCollidable(false);
        for(Player other:Bukkit.getOnlinePlayers())if(!other.equals(p))other.hidePlayer(p);
    }
    private void reveal(Player p) {
        respawning.remove(p.getUniqueId());
        p.setInvulnerable(false);p.setCollidable(true);
        for(Player other:Bukkit.getOnlinePlayers())if(!other.equals(p))other.showPlayer(p);
    }
    /** A team loses the round once it has no active bed and no player left standing (or no member at all). */
    private void checkWin() {
        if(!state.equals("running")||training)return;
        boolean[] lost=new boolean[2];
        for(int side=0;side<2;side++){int team=side;
            boolean members=sides.entrySet().stream().anyMatch(e->e.getValue()==team&&member(e.getKey()));
            boolean standing=sides.entrySet().stream().anyMatch(e->e.getValue()==team&&!eliminated.contains(e.getKey()));
            lost[side]=!members||(activeBeds(side)==0&&!standing);}
        if(!lost[0]&&!lost[1])return;
        if(lost[0]&&lost[1]){abort("draw");return;}
        int winner=lost[0]?1:0;roundWins[winner]++;
        boolean deserted=sides.entrySet().stream().noneMatch(e->e.getValue()==1-winner&&member(e.getKey()));
        if(rounds())plugin.event("round_finished",RushPlugin.fields("round",round,"winner",winner,"score",Arrays.asList(roundWins[0],roundWins[1]),"seconds",elapsed),false);
        if(roundWins[winner]>=bestOf/2+1||deserted){finish(winner);return;}
        state="round_end";roundEnd=Math.max(1,value("round_end_seconds"));
        broadcast("<gold><bold>Manche "+round+" pour l’équipe</bold></gold> "+Text.side(winner)+" <gray>— score</gray> <light_purple>"+roundWins[1]+"</light_purple> <gray>-</gray> <gold>"+roundWins[0]+"</gold>");
        for(Player p:Bukkit.getOnlinePlayers()){Integer side=sides.get(p.getUniqueId());if(side==null)continue;
            Text.title(p,side==winner?"<gold><bold>MANCHE GAGNÉE":"<red><bold>MANCHE PERDUE","<light_purple>"+roundWins[1]+"</light_purple> <gray>-</gray> <gold>"+roundWins[0],5,60,10);}
    }
    /** A best of 1 is a plain game: no round number, score or round events anywhere. */
    private boolean rounds(){return bestOf>1;}
    /** Placed blocks removed, mined map blocks put back. */
    @SuppressWarnings("deprecation")
    private void restoreBlocks() {
        for(String k:placed)block(k).setType(Material.AIR,false);
        placed.clear();
        for(Map.Entry<String,int[]> entry:mined.entrySet()) {
            Block b=block(entry.getKey());
            b.setTypeIdAndData(entry.getValue()[0],(byte)entry.getValue()[1],false);
            guard.changed(b); // Clients still show the hole for a moment.
        }
        mined.clear();
    }
    /** Back to the initial map: placed blocks, loose entities, beds, health, inventories and timers. */
    private void resetRound() {
        round++;
        restoreBlocks();
        for(UUID id:new ArrayList<>(respawning)){Player p=Bukkit.getPlayer(id);if(p!=null)reveal(p);}
        for(Entity entity:plugin.world.getEntities())
            if(entity instanceof Item||entity instanceof TNTPrimed||entity instanceof Projectile||entity instanceof FallingBlock)entity.remove();
        for(BedState b:beds){b.active=true;placeBed(b);}
        maxHealth[0]=maxHealth[1]=20;
        eliminated.clear();eliminated.addAll(forfeited);
        spawned.clear();destroyedBeds[0]=destroyedBeds[1]=0;pearls.clear();lastAttacker.clear();lastHit.clear();fellInVoid.clear();genTicks.clear();motions.clear();knocks.clear();
        elapsed=0;generatorTicks=0;countdown=5;state="countdown";
        for(UUID id:sides.keySet()){Player p=Bukkit.getPlayer(id);if(p==null||!member(id))continue;
            p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);p.setMaxHealth(20);p.setHealth(20);
            p.setGameMode(GameMode.ADVENTURE);p.teleport(spawn(sides.get(id)));}
        plugin.event("round_reset",RushPlugin.fields("round",round),false);
    }
    private void finish(int winner) {
        state="finished";
        result=new JsonObject();result.addProperty("match",plugin.config.get("id").getAsString());result.addProperty("winner",winner);
        JsonObject scores=new JsonObject();
        for(Map.Entry<UUID,int[]> entry:stats.entrySet()){int[] s=entry.getValue();JsonObject score=new JsonObject();score.addProperty("kills",s[0]);score.addProperty("deaths",s[1]);score.addProperty("beds",s[2]);scores.add(entry.getKey().toString(),score);}
        result.add("stats",scores);
        postGame=value("post_game_seconds");
        broadcast("<gold><bold>Victoire de l’équipe</bold></gold> "+Text.side(winner)+" <gold><bold>!</bold></gold> <gray>"+(rounds()?"("+roundWins[winner]+" - "+roundWins[1-winner]+") ":"")
            +"Retour au spawn dans "+Text.clock(postGame)+", ou avec le lit de ta barre.</gray>");
        for(UUID id:new ArrayList<>(respawning)){Player p=Bukkit.getPlayer(id);if(p!=null)reveal(p);}
        // A player killed by the last blow is still inside its death event. Healing it here cancelled its respawn (dead
        // means no health left) and the server empties its inventory after the event: no item until a reconnection.
        // Its respawn, on the next tick, sets the after-game state.
        for(Player p:Bukkit.getOnlinePlayers())if(sides.containsKey(p.getUniqueId())&&!p.isDead())afterGame(p);
        for(Player p:Bukkit.getOnlinePlayers()) {
            Integer side=sides.get(p.getUniqueId());if(side==null)continue;
            if(side==winner){Text.title(p,"<gold><bold>VICTOIRE !","<gray>Bien joué",5,70,15);Text.sound(p,Sound.ENTITY_FIREWORK_TWINKLE,1f);}
            else{Text.title(p,"<red><bold>DÉFAITE","<gray>Ce sera pour la prochaine",5,70,15);Text.sound(p,Sound.ENTITY_VILLAGER_NO,0.8f);}
        }
        plugin.event("game_finished",RushPlugin.fields("winner",winner,"seconds",elapsed,"rounds",Arrays.asList(roundWins[0],roundWins[1])),false);
        guard.summary();
        Bukkit.getScheduler().runTaskLater(plugin,this::submit,60);
    }
    /** After the result: free flight, no PvP (damage needs playing()), an empty inventory and the item back to the spawn. */
    private void afterGame(Player p) {
        p.setGameMode(GameMode.SURVIVAL);p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);
        p.setHealth(p.getMaxHealth());p.setFoodLevel(20);p.setFireTicks(0);
        for(org.bukkit.potion.PotionEffect effect:p.getActivePotionEffects())p.removePotionEffect(effect.getType());
        p.getInventory().setItem(4,RushItems.leaveItem());p.getInventory().setHeldItemSlot(4);
        if(plugin.moderation.isAdmin(p)){p.getInventory().setItem(2,RushItems.rematchItem());p.getInventory().setItem(6,RushItems.endGameItem());}
        p.setAllowFlight(true);p.setFlying(!p.isOnGround());
        plugin.resync(p); // No respawn here to resend the inventory: clear any ghost item left on the client.
    }
    private void abort(String reason){state="finished";abortReason=reason;guard.summary();
        if(reason.startsWith("draw"))for(Player p:Bukkit.getOnlinePlayers())Text.title(p,"<yellow><bold>MATCH NUL","<gray>Aucun point attribué",5,60,10);
        submit();}
    private void submit() {
        if(sending)return;sending=true;
        JsonObject payload=result;
        if(abortReason!=null){payload=new JsonObject();payload.addProperty("match",plugin.config.get("id").getAsString());payload.addProperty("reason",abortReason);}
        plugin.api.post(abortReason==null?"/result":"/abort",payload,r->plugin.event("result_acknowledged",RushPlugin.fields(),false),error->{sending=false;plugin.getLogger().warning("Résultat en attente : "+error);});
    }
    /** Chat prefix for a participant (team color, gray when eliminated). */
    String chatName(Player p) {
        Integer side=sides.get(p.getUniqueId());
        if(side==null)return spectators.contains(p.getUniqueId())?"<aqua>[Staff]</aqua> <white>"+p.getName():"<gray>"+p.getName();
        return eliminated.contains(p.getUniqueId())?"<dark_gray>[Éliminé] <gray>"+p.getName():(side==0?"<gold>[Orange] ":"<light_purple>[Rose] ")+p.getName();
    }
}
