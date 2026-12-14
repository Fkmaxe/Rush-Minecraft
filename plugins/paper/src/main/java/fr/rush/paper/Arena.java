package fr.rush.paper;

import com.google.gson.*;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.*;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import java.util.*;

/**
 * One Rush MDT match on one map: rounds (best of N), destructible beds, PvP, generators,
 * shop NPCs and the in-game HUD.
 */
final class Arena implements Listener {
    /** Live state of a map bed: initial owner (-1 neutral) and whether it still stands. */
    static final class BedState { final GameMap.Bed node; final int owner; boolean active=true;
        BedState(GameMap.Bed node){this.node=node;owner=node.owner;} }
    private static final int JOIN_TIMEOUT=120;
    private final int suddenDeath,timeLimit;
    private final RushPlugin plugin;
    final GameMap map;
    private final String mode;
    private final Map<UUID,Integer> sides=new HashMap<>();
    private final Map<UUID,int[]> stats=new HashMap<>();
    private final Set<UUID> eliminated=new HashSet<>();
    private final Set<UUID> fellInVoid=new HashSet<>();
    private final Set<UUID> temporarySneak=new HashSet<>();
    private final Set<UUID> spawned=new HashSet<>();
    private final int[] destroyedBeds={0,0};
    private final Set<String> placed=new HashSet<>();
    /** Map blocks players may mine; restored at the next round. */
    private static final Set<Material> MINEABLE=EnumSet.of(Material.SMOOTH_SANDSTONE,Material.CUT_SANDSTONE,Material.END_STONE,Material.DARK_OAK_FENCE); // CUT_SANDSTONE: the 1.9.4 "smooth sandstone".
    private final Map<String,org.bukkit.block.data.BlockData> mined=new HashMap<>();
    /** Dead players waiting on their bed: hidden from everyone, motionless, not spectators. */
    private final Set<UUID> respawning=new HashSet<>();
    private final Map<UUID,UUID> lastAttacker=new HashMap<>();
    private final Map<UUID,Long> lastHit=new HashMap<>();
    private final Map<UUID,Long> protectedUntil=new HashMap<>();
    private final Map<UUID,GameMap.Npc> npcEntities=new HashMap<>();
    private final Set<UUID> spectators=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final List<BedState> beds=new ArrayList<>();
    private final Set<UUID> forfeited=new HashSet<>();
    private final Map<UUID,Integer> pearls=new HashMap<>();
    /** Ticks per generator and resource: a "tout" generator keeps one schedule per resource. */
    private final Map<GameMap.Gen,Map<String,Integer>> genTicks=new HashMap<>();
    private final Map<UUID,ArmorStand> tntLabels=new HashMap<>();
    /** Each player's latest motion, from his moves or a blast: Paper keeps no client velocity for a push to add to. */
    private final Map<UUID,Motion> motions=new HashMap<>();
    private record Motion(TntPhysics.Velocity velocity,int tick,boolean blast){}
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
        bestOf=plugin.items.seconds("best_of");
        for(GameMap.Bed bed:map.beds)beds.add(new BedState(bed));
        JsonArray rosters=match.getAsJsonArray("teams");
        for(int side=0;side<2;side++)for(JsonElement e:rosters.get(side).getAsJsonArray()) {
            UUID id=UUID.fromString(e.getAsString());sides.put(id,side);stats.put(id,new int[3]);
        }
    }
    private Location spawn(int side){return map.spawn(plugin.world,side);}
    private String key(Block b){return b.getX()+":"+b.getY()+":"+b.getZ();}
    private double pvp(String key){return plugin.config.getAsJsonObject("pvp").get(key).getAsDouble();}
    private double pvp(String key,double fallback){return plugin.config.getAsJsonObject("pvp").has(key)?pvp(key):fallback;}
    String mode(){return mode;}
    int side(Player p){return sides.getOrDefault(p.getUniqueId(),0);}
    private boolean rule(String key){return plugin.items.enabled(key);}
    private int value(String key){return plugin.items.seconds(key);}
    private BedState state(GameMap.Bed node){return beds.stream().filter(b->b.node==node).findFirst().orElse(null);}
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
    private boolean shielded(Player p){return System.currentTimeMillis()<protectedUntil.getOrDefault(p.getUniqueId(),0L);}
    private String colored(UUID id){return "<"+Text.sideColor(sides.getOrDefault(id,0))+">"+name(id)+"</"+Text.sideColor(sides.getOrDefault(id,0))+">";}
    private String name(UUID id){Player p=Bukkit.getPlayer(id);return p!=null?p.getName():Optional.ofNullable(Bukkit.getOfflinePlayer(id).getName()).orElse("?");}
    private void broadcast(String text){for(Player p:Bukkit.getOnlinePlayers())Text.send(p,text);}
    private void everyone(Sound sound,float pitch){for(Player p:Bukkit.getOnlinePlayers())Text.sound(p,sound,pitch);}

    void build() {
        Layout.generate(plugin.world,map);
        plugin.world.getWorldBorder().setCenter(map.borderX,map.borderZ);plugin.world.getWorldBorder().setSize(map.borderSize);
        plugin.world.setSpawnLocation(spawn(0));
        for(GameMap.Npc npc:map.npcs)spawnNpc(npc);
        board=Bukkit.getScoreboardManager().getNewScoreboard();
        for(int side=0;side<2;side++) {
            teams[side]=board.registerNewTeam(side+(side==0?"orange":"rose"));
            teams[side].color(side==0?NamedTextColor.GOLD:NamedTextColor.LIGHT_PURPLE);
            teams[side].prefix(Text.mm(side==0?"<gold>[O] ":"<light_purple>[R] "));
            teams[side].setAllowFriendlyFire(false);
        }
        sidebar=new Sidebar(board,"<gold><bold>RUSH MDT</bold></gold>"+(rounds()?" <dark_gray>•</dark_gray> <yellow>BO"+bestOf:""));
        Bukkit.getScheduler().runTaskTimer(plugin,this::tick,20,20);
        Bukkit.getScheduler().runTaskTimer(plugin,this::generators,5,5);
        Bukkit.getScheduler().runTaskTimer(plugin,this::tntCountdowns,1,1);
        // A saved map carries its beds as blocks: report them so a broken map is visible in the logs,
        // then repaint each bed in its owner's color (white for neutral islands).
        List<Boolean> bedBlocks=new ArrayList<>();
        for(BedState b:beds){bedBlocks.add(map.bedOf(map.foot(plugin.world,b.node))==b.node);placeBed(b);}
        if(bedBlocks.contains(false))plugin.getLogger().warning("Map "+map.name+" : lit introuvable "+bedBlocks);
        plugin.event("arena_created",Map.of("players",sides.size(),"map",map.name,"beds",bedBlocks,"npcs",npcEntities.size(),"pvp",plugin.config.getAsJsonObject("pvp"),"rules",plugin.items.rules,"shop_offers",plugin.items.offers.size()),false);
    }
    private void spawnNpc(GameMap.Npc npc) {
        Villager v=plugin.world.spawn(new Location(plugin.world,npc.x,npc.y,npc.z,(float)npc.yaw,0),Villager.class,villager->{
            villager.setAI(false);villager.setGravity(false);villager.setInvulnerable(true);villager.setSilent(true);villager.setCollidable(false);villager.setPersistent(false); // May stand half inside a block.
            villager.setProfession(profession(npc.shop));
            villager.customName(Text.mm("<yellow><bold>"+GameMap.shopLabel(npc.shop)+"</bold></yellow>"));
            villager.setCustomNameVisible(true);
        });
        npcEntities.put(v.getUniqueId(),npc);
    }
    static Villager.Profession profession(String shop) {
        return switch(shop){case "blocs"->Villager.Profession.MASON;case "armes"->Villager.Profession.WEAPONSMITH;case "armures"->Villager.Profession.ARMORER;default->Villager.Profession.TOOLSMITH;};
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
                        Text.title(p,rounds()?"<green><bold>Manche "+round:"<green><bold>C’est parti !","<gray>Protège les lits de départ de ton équipe",0,30,10);Text.sound(p,Sound.ENTITY_PLAYER_LEVELUP,1f);}
                    broadcast((rounds()?"<green><bold>Manche "+round+" !</bold></green>":"<green><bold>La partie commence !</bold></green>")+" <gray>Chaque lit détruit donne +"+value("heart_bonus")/2+" cœurs à ton équipe (maximum +"+value("heart_bonus_cap")/2+"). Boutique : clic droit sur un PNJ.</gray>");
                    plugin.event(round==1?"game_started":"round_started",Map.of("round",round),false);
                    checkWin();
                } else for(Player p:Bukkit.getOnlinePlayers()){
                    String color=countdown>=3?"green":countdown>=1?"yellow":"red";
                    Text.title(p,"<"+color+"><bold>"+(countdown+1),"<gray>Préparez-vous",0,25,0);Text.sound(p,Sound.BLOCK_NOTE_BLOCK_PLING,0.8f+0.2f*(5-countdown));
                }
            } else {state="waiting";countdown=5;}
            if(round==1&&seconds>JOIN_TIMEOUT)abort("roster_join_timeout");
        } else if(state.equals("running")) {
            elapsed++;
            updateTrackers();
            if(elapsed==suddenDeath-60)broadcast("<yellow>⚠ Mort subite dans 1 minute :</yellow> <gray>les lits seront détruits.</gray>");
            if(elapsed==suddenDeath){beds.forEach(this::removeBed);plugin.event("sudden_death",Map.of(),false);broadcast("<red><bold>Mort subite !</bold></red> <gray>Les lits sont détruits.</gray>");
                for(Player p:Bukkit.getOnlinePlayers())Text.title(p,"<red><bold>MORT SUBITE","<gray>Plus aucune réapparition",5,40,10);everyone(Sound.ENTITY_ENDER_DRAGON_GROWL,1f);}
            if(elapsed>=timeLimit)abort("draw_time_limit");
            if(elapsed%30==0)plugin.event("performance",Map.of("tps",Bukkit.getTPS()[0],"players",Bukkit.getOnlinePlayers().size()),true);
        } else if(state.equals("round_end")&&--roundEnd<=0)resetRound();
        else if(state.equals("finished")){if(postGame>0)postGame--;if(seconds%5==0&&!sending)submit();}
        hud();
    }
    /** Every 5 ticks: each generator keeps its own period (half a second is possible). */
    private void generators() {
        if(!state.equals("running"))return;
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
        int count=plugin.world.getNearbyEntities(loc,2,2,2).stream().filter(e->e instanceof Item i&&i.getItemStack().getType()==type).mapToInt(e->((Item)e).getItemStack().getAmount()).sum();
        if(count<plugin.items.seconds("generator_cap")){
            Item drop=plugin.world.dropItem(loc,RushItems.named(new ItemStack(type)));drop.setVelocity(new Vector());
            plugin.event("resource_spawn",Map.of("material",type.name(),"elapsed_seconds",generatorTicks/20.0,"at",List.of(loc.getX(),loc.getY(),loc.getZ())),true);
        }
    }
    private void expire(Item item){Bukkit.getScheduler().runTaskLater(plugin,()->{if(item.isValid()){plugin.event("item_expired",Map.of("material",item.getItemStack().getType().name(),"amount",item.getItemStack().getAmount()),true);item.remove();}},plugin.items.seconds("item_despawn_seconds")*20L);}
    @EventHandler public void itemSpawn(ItemSpawnEvent e){expire(e.getEntity());}
    private void updateTrackers(){
        for(Player p:Bukkit.getOnlinePlayers())if(playing(p)&&(plugin.items.id(p.getInventory().getItemInMainHand()).equals("tracker")||plugin.items.id(p.getInventory().getItemInOffHand()).equals("tracker"))){
            Player target=Bukkit.getOnlinePlayers().stream().filter(q->playing(q)&&side(q)!=side(p)).min(Comparator.comparingDouble(q->q.getLocation().distanceSquared(p.getLocation()))).orElse(null);
            if(target==null){Text.actionBar(p,"<gray>Aucun adversaire vivant");continue;}
            p.setCompassTarget(target.getLocation());Text.actionBar(p,"<gold>Traqueur</gold> <gray>→</gray> "+colored(target.getUniqueId())+" <white>"+(int)p.getLocation().distance(target.getLocation())+" m");
        }
    }

    // ------------------------------------------------------------------ HUD
    private int alive(int side){return (int)sides.entrySet().stream().filter(e->e.getValue()==side&&!eliminated.contains(e.getKey())&&Bukkit.getPlayer(e.getKey())!=null).count();}
    private void hud() {
        if(sidebar==null)return;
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
            p.playerListName(Text.mm((out?"<dark_gray><st>":"<"+Text.sideColor(side)+">")+p.getName()+(out?"</st></dark_gray>":"</"+Text.sideColor(side)+">")+" <gray>"+s[0]+"⚔"));
            p.sendPlayerListHeaderAndFooter(Text.mm("\n<gold><bold>RUSH MDT</bold></gold> <yellow>"+mode+(rounds()?" BO"+bestOf:"")+"</yellow> <dark_gray>•</dark_gray> <white>"+map.name+"</white>\n"),
                Text.mm("\n<gray>Kills :</gray> <yellow>"+s[0]+"</yellow> <dark_gray>|</dark_gray> <gray>Morts :</gray> <red>"+s[1]+"</red> <dark_gray>|</dark_gray> <gray>Lits :</gray> <aqua>"+s[2]
                    +"</aqua>\n<gray>Ping :</gray> <white>"+p.getPing()+" ms</white>\n"));
        }
    }

    private void equip(Player p) {
        p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);
        plugin.items.equipStarter(p,side(p),spawned.add(p.getUniqueId()));
        p.getActivePotionEffects().forEach(effect->p.removePotionEffect(effect.getType()));p.setAbsorptionAmount(0);
        setMaxHealth(p,maxHealth[side(p)]);p.setHealth(maxHealth[side(p)]);p.setFireTicks(0);p.setFallDistance(0);plugin.combat(p);
        pearls.remove(p.getUniqueId());
        protectedUntil.put(p.getUniqueId(),System.currentTimeMillis()+plugin.items.seconds("spawn_protection_seconds")*1000L);
        plugin.event("player_equipped",Map.of("player",p.getUniqueId().toString(),"side",side(p)),true);
    }
    private static void setMaxHealth(Player p,double value) {
        var attribute=p.getAttribute(Attribute.MAX_HEALTH);if(attribute!=null)attribute.setBaseValue(value);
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
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,Text.mm("<red>Tu n’es pas inscrit à cette partie."));
    }
    @EventHandler public void login(PlayerLoginEvent e) {
        UUID id=e.getPlayer().getUniqueId();
        if(!sides.containsKey(id)&&!spectators.contains(id))e.disallow(PlayerLoginEvent.Result.KICK_OTHER,Text.mm("<red>Tu n’es pas inscrit à cette partie."));
    }
    private void spectate(Player p) {
        p.setScoreboard(board);p.getInventory().clear();p.setGameMode(GameMode.SPECTATOR);
        p.teleport(mid());
        Text.title(p,"<aqua><bold>Spectateur","<gray>Vanish actif • les joueurs ne te voient pas",10,50,10);
        Text.send(p,"<aqua>Tu observes</aqua> <white>"+plugin.config.get("id").getAsString()+"</white> <gray>("+mode+" • "+map.name+").</gray> "
            +"<click:run_command:'/staff'><hover:show_text:\"<gray>Outils de modération\"><aqua><bold>[Menu staff]</bold></aqua></hover></click> "
            +"<click:run_command:'/rush leave'><hover:show_text:\"<gray>Retour au lobby\"><red><bold>[Quitter]</bold></red></hover></click>");
        p.sendMessage(Text.mm("  <gray>• Touches numériques (mode spectateur) ou</gray> <white>/goto <pseudo></white><gray> : suivre un joueur.</gray>".replace("<pseudo>","\\<pseudo>")));
        p.sendMessage(Text.mm("  <gray>•</gray> <white>/invsee</white><gray>,</gray> <white>/freeze</white><gray>,</gray> <white>/kick</white><gray>,</gray> <white>/mute</white><gray>,</gray> <white>/ban</white><gray> fonctionnent ici.</gray>"));
        plugin.event("spectator_joined",Map.of("player",p.getUniqueId().toString()),false);
    }
    @EventHandler public void join(PlayerJoinEvent e) {
        Player p=e.getPlayer();
        if(spectators.contains(p.getUniqueId())&&!sides.containsKey(p.getUniqueId())){spectate(p);return;}
        if(respawning.contains(p.getUniqueId()))reveal(p); // Left while waiting: the pending respawn still applies.
        for(UUID id:respawning){Player hidden=Bukkit.getPlayer(id);if(hidden!=null)p.hidePlayer(plugin,hidden);}
        Integer side=sides.get(p.getUniqueId());if(side==null)return;
        p.setScoreboard(board);teams[side].addEntry(p.getName());
        p.teleport(spawn(side));p.getInventory().clear();
        p.setGameMode(eliminated.contains(p.getUniqueId())?GameMode.SPECTATOR:GameMode.ADVENTURE);
        Text.title(p,"<gold><bold>Rush "+mode,"<gray>Carte <white>"+map.name+"</white> • équipe "+Text.side(side),10,50,10);
        Text.send(p,"<gray>Tu joues dans l’équipe</gray> "+Text.side(side)+"<gray>. Protège tes lits de départ et détruis les lits adverses et intermédiaires !</gray>");
        if(state.equals("running")&&!eliminated.contains(p.getUniqueId())){p.setGameMode(GameMode.SURVIVAL);equip(p);}
        if(state.equals("finished"))afterGame(p);
        hud();
    }
    /** Between the first start and the end, leaving is a forfeit (also between rounds). */
    private boolean inMatch(){return state.equals("running")||state.equals("round_end")||(state.equals("countdown")&&round>1);}
    @EventHandler public void quit(PlayerQuitEvent e){motions.remove(e.getPlayer().getUniqueId());if(inMatch()&&sides.containsKey(e.getPlayer().getUniqueId())&&!eliminated.contains(e.getPlayer().getUniqueId())){
        broadcast(colored(e.getPlayer().getUniqueId())+" <gray>a quitté la partie</gray> <dark_red>(abandon)</dark_red>");forfeit(e.getPlayer());}}
    void forfeit(Player p) {
        if(!inMatch())return;
        forfeited.add(p.getUniqueId());
        if(eliminated.add(p.getUniqueId())){plugin.event("player_forfeit",Map.of("player",p.getUniqueId().toString()),false);checkWin();}
    }
    @EventHandler public void move(PlayerMoveEvent e) {
        Player p=e.getPlayer();if(!sides.containsKey(p.getUniqueId()))return;
        if(state.equals("waiting")||state.equals("countdown")||respawning.contains(p.getUniqueId())) {
            // Before the start and while waiting to respawn: the player may look around but not move.
            Location from=e.getFrom(),to=e.getTo();
            if(from.getX()!=to.getX()||from.getY()!=to.getY()||from.getZ()!=to.getZ())e.setTo(from.clone().setDirection(to.getDirection()));
        } else if(state.equals("finished")&&e.getTo().getY()<Math.min(map.voidY,0)){e.setTo(spawn(sides.get(p.getUniqueId())));
        } else if(playing(p)&&e.getTo().getY()<Math.min(map.voidY,0)){fellInVoid.add(p.getUniqueId());p.setHealth(0);}
    }

    // ------------------------------------------------------------------ world rules
    @EventHandler public void interact(PlayerInteractEntityEvent e) {
        GameMap.Npc npc=npcEntities.get(e.getRightClicked().getUniqueId());
        if(npc==null)return;
        e.setCancelled(true);Player p=e.getPlayer();
        if(!playing(p))return;
        if(npc.shop.equals("tout"))plugin.menus.shop(p);else plugin.menus.category(p,npc.shop,false);
    }
    @EventHandler public void protectNpc(EntityDamageByEntityEvent e){if(npcEntities.containsKey(e.getEntity().getUniqueId()))e.setCancelled(true);}
    @EventHandler public void interact(PlayerInteractEvent e) {
        if(plugin.moderation.isFrozen(e.getPlayer()))return;
        if(plugin.items.id(e.getItem()).equals("fall_shield")){e.setUseItemInHand(Event.Result.DENY);return;}
        String endAction=RushItems.endAction(e.getItem());
        if(endAction!=null){e.setCancelled(true);if(e.getAction()!=Action.PHYSICAL)e.getPlayer().performCommand("rush "+endAction);return;}
        if(e.getAction()==Action.RIGHT_CLICK_BLOCK&&e.getClickedBlock()!=null&&e.getClickedBlock().getType()==Material.TNT)
            plugin.event("tnt_interact",Map.of("player",e.getPlayer().getUniqueId().toString(),"item",e.getItem()==null?"AIR":e.getItem().getType().name(),"block",key(e.getClickedBlock()),"use_block",e.useInteractedBlock().name(),"playing",playing(e.getPlayer())),true);
        if(e.getAction()==Action.RIGHT_CLICK_BLOCK&&e.getClickedBlock()!=null&&e.getClickedBlock().getBlockData() instanceof org.bukkit.block.data.type.Bed){
            Player p=e.getPlayer();boolean sneaking=p.isSneaking();
            if(playing(p)&&e.getItem()!=null&&e.getItem().getType().isBlock()) {
                // Paper #13707 returns before item placement when block use is DENY.
                // Let native placement handle collision, orientation, consumption and BlockPlaceEvent,
                // bypassing only the bed interaction for this tick. Never override a real sneak input.
                if(!sneaking){p.setSneaking(true);temporarySneak.add(p.getUniqueId());
                    Bukkit.getScheduler().runTask(plugin,()->{if(temporarySneak.remove(p.getUniqueId())&&p.isOnline())p.setSneaking(false);});}
                e.setUseInteractedBlock(Event.Result.DEFAULT);e.setUseItemInHand(Event.Result.ALLOW);
            } else e.setUseInteractedBlock(Event.Result.DENY);
            plugin.event("bed_interact",Map.of("action",e.getAction().name(),"item",e.getItem()==null?"AIR":e.getItem().getType().name(),"hand",String.valueOf(e.getHand()),"sneaking",sneaking,"use_block",e.useInteractedBlock().name(),"use_item",e.useItemInHand().name()),true);
        }
    }
    @EventHandler public void sneak(PlayerToggleSneakEvent e){temporarySneak.remove(e.getPlayer().getUniqueId());}
    @EventHandler public void drop(PlayerDropItemEvent e){if(plugin.items.starter(e.getItemDrop().getItemStack())||state.equals("finished"))e.setCancelled(true);}
    @EventHandler(ignoreCancelled=true) public void pickup(EntityPickupItemEvent e){
        if(e.getEntity() instanceof Player p&&(respawning.contains(p.getUniqueId())||state.equals("finished")))e.setCancelled(true);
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
        // The two blocks right above a spawn bed stay free (the respawn spot).
        GameMap.Bed under=map.bedOf(b.getRelative(org.bukkit.block.BlockFace.DOWN));
        if(under==null)under=map.bedOf(b.getRelative(org.bukkit.block.BlockFace.DOWN,2));
        if(under!=null&&under.main()){e.setCancelled(true);Text.actionBar(p,"<red>Impossible de poser un bloc sur un lit de spawn");return;}
        placed.add(key(b));
    }
    @EventHandler(priority=EventPriority.MONITOR) public void placeLog(BlockPlaceEvent e){plugin.event("block_place",Map.of("player",e.getPlayer().getUniqueId().toString(),"block",key(e.getBlock()),"material",e.getBlock().getType().name(),"cancelled",e.isCancelled()),true);}
    @EventHandler public void breakBlock(BlockBreakEvent e) {
        Player p=e.getPlayer();Block b=e.getBlock();
        if(!playing(p)){e.setCancelled(true);return;}
        if(map.bedOf(b)!=null){e.setCancelled(true);Text.actionBar(p,"<yellow>Un lit ne se détruit qu’avec une TNT.");return;}
        if(placed.remove(key(b)))return;
        if(MINEABLE.contains(b.getType())){mined.putIfAbsent(key(b),b.getBlockData().clone());return;}
        e.setCancelled(true);
    }
    /** Broken blocks drop under the same name as bought ones. */
    @EventHandler public void blockDrops(BlockDropItemEvent e){for(Item item:e.getItems())item.setItemStack(RushItems.named(item.getItemStack()));}
    private void placeBed(BedState b){Layout.placeBed(map.foot(plugin.world,b.node),b.node.face(),b.owner);}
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
        for(Player mate:Bukkit.getOnlinePlayers())if(playing(mate)&&side(mate)==team){setMaxHealth(mate,maxHealth[team]);mate.setHealth(Math.min(maxHealth[team],mate.getHealth()+gained));}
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
            else Text.sound(viewer,Sound.ENTITY_ENDER_DRAGON_GROWL,1.2f);
        }
        plugin.event("bed_destroyed",Map.of("bed",b.node.id,"bed_type",b.node.type,"side",previous,"team",team,"player",p.getUniqueId().toString(),"max_health",maxHealth[team]),false);
    }
    private void extraBedRewards(int team,Player breaker) {
        JsonObject rewards=plugin.items.rules.getAsJsonObject("extra_bed_rewards");
        if(rewards.size()==0)return;
        // Special drops land on the generators of the team's spawn island(s).
        List<Location> points=map.generators.stream().filter(g->map.spawnTeam(g)==team)
            .map(g->new Location(plugin.world,g.x,g.y,g.z)).toList();
        if(points.isEmpty())points=List.of(spawn(team).add(0,0.5,0));
        for(var reward:rewards.entrySet())for(int i=0;i<points.size();i++) {
            int amount=RushRules.rewardShare(reward.getValue().getAsInt(),points.size(),i);
            if(amount==0)continue;
            Item item=plugin.world.dropItem(points.get(i),RushItems.named(new ItemStack(Material.valueOf(reward.getKey()),amount)));
            item.setVelocity(new Vector());
        }
        broadcast("<gold><bold>BOOM !</bold></gold> <yellow>Lit intermédiaire détruit par "+breaker.getName()+" ! Objets supplémentaires au spawn de l’équipe");
        plugin.event("extra_bed_rewards",Map.of("team",team,"player",breaker.getUniqueId().toString(),"beds",destroyedBeds[team],"rewards",rewards),false);
    }
    private void tntCountdowns() {
        Set<UUID> live=new HashSet<>();
        if(state.equals("running"))for(TNTPrimed tnt:plugin.world.getEntitiesByClass(TNTPrimed.class)) {
            UUID id=tnt.getUniqueId();live.add(id);
            Location at=tnt.getLocation().add(0,0.7,0);
            ArmorStand label=tntLabels.computeIfAbsent(id,key->plugin.world.spawn(at,ArmorStand.class,a->{
                a.setVisible(false);a.setMarker(true);a.setGravity(false);a.setInvulnerable(true);
                a.setPersistent(false);a.setCustomNameVisible(true);
            }));
            label.teleport(at);label.customName(Text.mm("<red>"+RushRules.fuseLabel(tnt.getFuseTicks())));
        }
        tntLabels.entrySet().removeIf(entry->{if(live.contains(entry.getKey()))return false;entry.getValue().remove();return true;});
    }
    /** Anti-spam: an ignition is refused while the team already has max_tnt_per_team lit TNT. */
    @EventHandler(ignoreCancelled=true) public void prime(TNTPrimeEvent e) {
        if(!(e.getPrimingEntity() instanceof Player p)||!sides.containsKey(p.getUniqueId()))return;
        int max=value("max_tnt_per_team");if(max<=0)return;
        long lit=plugin.world.getEntitiesByClass(TNTPrimed.class).stream().filter(t->t.getSource() instanceof Player o&&sides.containsKey(o.getUniqueId())&&side(o)==side(p)).count();
        if(lit>=max){e.setCancelled(true);Text.actionBar(p,"<red>Limite : "+max+" TNT allumées par équipe");}
    }
    @EventHandler(priority=EventPriority.MONITOR) public void primeLog(TNTPrimeEvent e) {
        Block b=e.getBlock();
        plugin.event("tnt_prime",Map.of("cause",e.getCause().name(),"player",e.getPrimingEntity() instanceof Player p?p.getUniqueId().toString():"","block",key(b),"cancelled",e.isCancelled()),true);
    }
    /** Lit TNT falls straight down (vanilla throws it aside); TNT lit by a blast gets a full fuse and keeps its igniter. */
    @EventHandler(ignoreCancelled=true) public void primed(EntitySpawnEvent e) {
        if(!(e.getEntity() instanceof TNTPrimed tnt))return;
        tnt.setVelocity(new Vector(0,tnt.getVelocity().getY(),0));
        // Only a blast lights TNT with less than the vanilla fuse (10 to 29 ticks).
        int chain=value("chain_tnt_fuse_seconds")*20;
        if(chain>0&&tnt.getFuseTicks()<VANILLA_FUSE)tnt.setFuseTicks(chain);
    }
    @EventHandler(ignoreCancelled=true) public void pearl(com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent e) {
        if(!(e.getProjectile() instanceof EnderPearl))return;
        Player p=e.getPlayer();int max=value("max_pearls_per_life");
        if(pearls.getOrDefault(p.getUniqueId(),0)>=max){e.setCancelled(true);e.setShouldConsume(false);Text.actionBar(p,"<red>"+(max==0?"Perles interdites":max+" perle(s) par vie"));return;}
        pearls.merge(p.getUniqueId(),1,Integer::sum);
    }
    @EventHandler public void fire(BlockIgniteEvent e){e.setCancelled(true);}
    @EventHandler public void combust(EntityCombustEvent e){e.setCancelled(true);}
    @EventHandler public void burn(BlockBurnEvent e){e.setCancelled(true);}
    @EventHandler public void creature(CreatureSpawnEvent e){if(!(e.getEntity() instanceof Villager)&&!(e.getEntity() instanceof ArmorStand))e.setCancelled(true);}
    @EventHandler public void explode(EntityExplodeEvent e) {
        // Bed blocks are never broken by the blast itself: hitBed decides (ally TNT, rules, destruction).
        Set<BedState> hit=new LinkedHashSet<>();
        e.blockList().removeIf(b->{GameMap.Bed node=map.bedOf(b);if(node==null)return false;hit.add(state(node));return true;});
        if(e.getEntity() instanceof TNTPrimed tnt)
            plugin.event("tnt_explode",Map.of("at",key(e.getLocation().getBlock()),"source",tnt.getSource()==null?"":tnt.getSource().getUniqueId().toString(),"beds",hit.stream().map(b->b.node.id).toList()),true);
        if(state.equals("running")&&e.getEntity() instanceof TNTPrimed tnt&&tnt.getSource() instanceof Player owner&&sides.containsKey(owner.getUniqueId()))
            for(BedState b:hit)hitBed(b,owner);
        // TNT breaks player blocks and the map's fences (restored with the other mined blocks).
        e.blockList().removeIf(b->{
            if(placed.remove(key(b)))return false;
            if(b.getType()==Material.DARK_OAK_FENCE){mined.putIfAbsent(key(b),b.getBlockData().clone());return false;}
            return true;});
        e.setYield(0);
        if(e.getEntity() instanceof TNTPrimed tnt&&state.equals("running"))launch(tnt,e.getLocation());
    }
    /**
     * TNTFuncraft jump: a player whose hitbox nears the TNT flies where he looks, plus the vanilla push; the others in
     * range only get the push, added to their motion. Blocks still stand during this event and shield as in vanilla.
     */
    private void launch(TNTPrimed tnt,Location center) {
        BoundingBox zone=tnt.getBoundingBox().expand(pvp("tnt_jump_reach",1.5));
        double divisor=pvp("tnt_jump_divisor",15),vertical=pvp("tnt_vertical");
        for(Player p:Bukkit.getOnlinePlayers()) {
            if(!playing(p)||p.isDead()||p.getWorld()!=center.getWorld())continue;
            double distance=p.getLocation().distance(center);
            if(distance>TntPhysics.RANGE)continue;
            double impact=TntPhysics.impact(distance,exposure(p,center));
            Location eye=p.getEyeLocation();
            TntPhysics.Velocity push=TntPhysics.push(eye.getX()-center.getX(),eye.getY()-center.getY(),eye.getZ()-center.getZ(),impact,attribute(p,Attribute.EXPLOSION_KNOCKBACK_RESISTANCE));
            boolean jump=zone.overlaps(p.getBoundingBox());
            Vector look=eye.getDirection();
            TntPhysics.Velocity velocity=(jump?TntPhysics.jump(look.getX(),look.getZ(),TntPhysics.legacyDamage(impact,attribute(p,Attribute.ARMOR)),divisor,vertical):motion(p)).plus(push).clamped();
            p.setVelocity(new Vector(velocity.x(),velocity.y(),velocity.z()));
            motions.put(p.getUniqueId(),new Motion(velocity,Bukkit.getCurrentTick(),true));
            if(jump){p.setFallDistance(0);plugin.event("tnt_launch",Map.of("player",p.getUniqueId().toString(),"velocity",List.of(velocity.x(),velocity.y(),velocity.z())),true);}
        }
    }
    /** Vanilla exposure of a player to an explosion: the share of his hitbox that sees its center. */
    private static double exposure(Player p,Location center) {
        BoundingBox box=p.getBoundingBox();World world=center.getWorld();
        return TntPhysics.seenPercent(box.getMinX(),box.getMinY(),box.getMinZ(),box.getMaxX(),box.getMaxY(),box.getMaxZ(),(x,y,z)->{
            Vector toward=new Vector(center.getX()-x,center.getY()-y,center.getZ()-z);double length=toward.length();
            return length<1e-6||world.rayTraceBlocks(new Location(world,x,y,z),toward,length,FluidCollisionMode.NEVER,true)==null;
        });
    }
    private static double attribute(Player p,Attribute attribute){var instance=p.getAttribute(attribute);return instance==null?0:instance.getValue();}
    /** Each player's motion from his last move; moves sent before a blast's velocity reached him would erase it. */
    @SuppressWarnings("deprecation") // The client's on-ground flag is the one its own physics used.
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void track(PlayerMoveEvent e) {
        Player p=e.getPlayer();Motion last=motions.get(p.getUniqueId());int tick=Bukkit.getCurrentTick();
        if(last!=null&&last.blast()&&tick-last.tick()<=echo(p))return;
        Location from=e.getFrom(),to=e.getTo();
        motions.put(p.getUniqueId(),new Motion(TntPhysics.momentum(to.getX()-from.getX(),to.getY()-from.getY(),to.getZ()-from.getZ(),p.isOnGround()),tick,false));
    }
    /** Ticks before a player's moves reflect a velocity sent to him: his round trip plus a margin. */
    private static int echo(Player p){return 2+(p.getPing()+49)/50;}
    /** The motion a push adds to: a recent blast's, gliding until the player's moves catch up, else his last move's. */
    private TntPhysics.Velocity motion(Player p) {
        Motion last=motions.get(p.getUniqueId());
        int age=last==null?Integer.MAX_VALUE:Bukkit.getCurrentTick()-last.tick();
        if(last==null||age>(last.blast()?40:3))return TntPhysics.momentum(0,0,0,true);  // Standing still.
        return last.blast()?TntPhysics.glide(last.velocity(),age):last.velocity();
    }

    // ------------------------------------------------------------------ PvP
    @EventHandler(priority=EventPriority.HIGH) public void damage(EntityDamageEvent e) {
        if(e.getEntity() instanceof Item item&&(e.getCause()==EntityDamageEvent.DamageCause.ENTITY_EXPLOSION||e.getCause()==EntityDamageEvent.DamageCause.BLOCK_EXPLOSION)) {
            e.setCancelled(true);
            plugin.event("item_explosion_protected",Map.of("material",item.getItemStack().getType().name(),"amount",item.getItemStack().getAmount()),true);
            return;
        }
        if(!(e.getEntity() instanceof Player p))return;
        if(!playing(p)||shielded(p)||e.getCause()==EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK){e.setCancelled(true);return;}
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
        else if(e instanceof EntityDamageByEntityEvent blast&&blast.getDamager() instanceof TNTPrimed tnt&&!e.isCancelled())tntDamage(e,p,tnt);
    }
    /**
     * TNT hurts its igniter and his enemies, not his teammates. For an enemy it counts as the igniter's hit: the blast
     * itself, or a fall into the void within 10 seconds, is his kill. Set here, since a fatal blast kills right away.
     */
    private void tntDamage(EntityDamageEvent e,Player p,TNTPrimed tnt) {
        UUID owner=tnt.getSource() instanceof Player source&&sides.containsKey(source.getUniqueId())?source.getUniqueId():null;
        boolean other=owner!=null&&!owner.equals(p.getUniqueId());
        if(other&&sides.get(owner).equals(sides.get(p.getUniqueId()))){e.setCancelled(true);return;}
        e.setDamage(e.getDamage()/plugin.items.number("tnt_damage_divisor"));  // Before armor, like the fall.
        if(other){lastAttacker.put(p.getUniqueId(),owner);lastHit.put(p.getUniqueId(),System.currentTimeMillis());}
    }
    @EventHandler(priority=EventPriority.MONITOR) public void damageLog(EntityDamageEvent e) {
        if(e.getEntity() instanceof Player p)plugin.event("damage",Map.of("player",p.getUniqueId().toString(),"cause",e.getCause().name(),"damage",e.getFinalDamage(),"cancelled",e.isCancelled()),true);
    }
    @SuppressWarnings("deprecation") // DamageModifier is the only API that replaces Paper's armor formula.
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void hit(EntityDamageByEntityEvent e) {
        if(!(e.getEntity() instanceof Player victim)||!(e.getDamager() instanceof Player attacker))return;
        if(!playing(attacker)||Objects.equals(sides.get(attacker.getUniqueId()),sides.get(victim.getUniqueId()))||shielded(attacker)){e.setCancelled(true);return;}
        // Fixed legacy-like weapon damage: removes cooldown scaling and modern axe/critical bonuses.
        double damage=switch(attacker.getInventory().getItemInMainHand().getType()) {
            case WOODEN_SWORD, GOLDEN_SWORD, IRON_PICKAXE -> 4; case STONE_SWORD, DIAMOND_PICKAXE -> 5; case IRON_SWORD -> 6; case DIAMOND_SWORD -> 7;
            case WOODEN_PICKAXE, GOLDEN_PICKAXE -> 2; case STONE_PICKAXE -> 3; default -> 1;
        };
        damage+=1.25*attacker.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.SHARPNESS);
        e.setDamage(damage);
        // 1.8 armor: 4 % per armor point, independent of the hit's damage (modern formula weakens armor against strong hits).
        var armorAttribute=victim.getAttribute(Attribute.ARMOR);
        double armor=armorAttribute==null?0:Math.min(20,armorAttribute.getValue());
        if(e.isApplicable(EntityDamageEvent.DamageModifier.ARMOR)) {
            double before=damage+e.getDamage(EntityDamageEvent.DamageModifier.HARD_HAT)+e.getDamage(EntityDamageEvent.DamageModifier.BLOCKING);
            double oldRemaining=before+e.getDamage(EntityDamageEvent.DamageModifier.ARMOR);
            double remaining=Math.max(0,before-damage*armor*0.04);
            e.setDamage(EntityDamageEvent.DamageModifier.ARMOR,remaining-before);
            // Changing one Bukkit modifier does not recalculate subsequent ones. Preserve Paper's
            // protection/resistance factors, but apply them to the corrected legacy armor damage.
            for(var modifier:List.of(EntityDamageEvent.DamageModifier.RESISTANCE,EntityDamageEvent.DamageModifier.MAGIC)) {
                if(!e.isApplicable(modifier))continue;
                double old=e.getDamage(modifier),adjusted=oldRemaining>0?old*remaining/oldRemaining:0;
                e.setDamage(modifier,adjusted);oldRemaining+=old;remaining=Math.max(0,remaining+adjusted);
            }
            if(e.isApplicable(EntityDamageEvent.DamageModifier.ABSORPTION))e.setDamage(EntityDamageEvent.DamageModifier.ABSORPTION,-Math.min(victim.getAbsorptionAmount(),remaining));
        }
        lastAttacker.put(victim.getUniqueId(),attacker.getUniqueId());lastHit.put(victim.getUniqueId(),System.currentTimeMillis());
        Vector delta=victim.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0);
        if(delta.lengthSquared()<0.001)delta=attacker.getLocation().getDirection().setY(0);
        if(delta.lengthSquared()<0.001)delta=new Vector(1,0,0);
        boolean sprint=attacker.isSprinting();
        int enchant=rule("allow_knockback_enchant")?attacker.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.KNOCKBACK):0;
        CombatPhysics.Impulse impulse=CombatPhysics.impulse(pvp("knockback_horizontal"),pvp("knockback_vertical"),pvp("knockback_sprint_horizontal"),
            pvp("knockback_sprint_vertical"),pvp("knockback_enchantment_horizontal",0.08),pvp("knockback_max_horizontal",0.48),pvp("knockback_max_vertical",0.32),
            sprint,enchant,victim.isOnGround(),victim.getVelocity().getY());
        Vector velocity=delta.normalize().multiply(impulse.horizontal()).setY(impulse.vertical());
        if(sprint)attacker.setSprinting(false);
        Bukkit.getScheduler().runTask(plugin,()->{if(!e.isCancelled()&&playing(victim)&&!victim.isDead())victim.setVelocity(velocity);});
        plugin.event("pvp_hit",Map.of("attacker",attacker.getUniqueId().toString(),"victim",victim.getUniqueId().toString(),
            "damage",e.getFinalDamage(),"armor",armor,"sprint",sprint,"distance",attacker.getLocation().distance(victim.getLocation()),"attacker_ping",attacker.getPing(),"victim_ping",victim.getPing(),
            "velocity",List.of(velocity.getX(),velocity.getY(),velocity.getZ()),"hurt_ticks",victim.getMaximumNoDamageTicks()),true);
    }
    @EventHandler public void knockback(EntityKnockbackEvent e){if(e.getEntity() instanceof Player)e.setCancelled(true);}

    // ------------------------------------------------------------------ death & respawn
    @EventHandler public void death(PlayerDeathEvent e) {
        Player p=e.getEntity();UUID id=p.getUniqueId();if(!sides.containsKey(id))return;
        // Only the three free leather pieces are excluded; all other equipment drops.
        e.deathMessage(null);e.setKeepInventory(false);
        List<ItemStack> loot=e.getDrops().stream().filter(i->!plugin.items.starter(i)).map(ItemStack::clone).toList();
        e.getDrops().clear();e.setDroppedExp(0);stats.get(id)[1]++;
        // Loot lands on the 3x3 square around the death block, without vanilla's random launch.
        Location feet=p.getLocation();java.util.concurrent.ThreadLocalRandom random=java.util.concurrent.ThreadLocalRandom.current();
        for(ItemStack stack:loot) {
            Location at=feet.getBlock().getLocation().add(0.5+random.nextDouble(-1.2,1.2),0.2,0.5+random.nextDouble(-1.2,1.2));
            plugin.world.dropItem(at,stack,item->item.setVelocity(new Vector()));
        }
        UUID killer=lastAttacker.remove(id);
        if(killer!=null&&System.currentTimeMillis()-lastHit.getOrDefault(id,0L)>=10000)killer=null;
        if(killer!=null)stats.get(killer)[0]++;
        boolean finalKill=activeBeds(sides.get(id))==0;
        if(finalKill){eliminated.add(id);}
        boolean void_=fellInVoid.remove(id);
        String how=killer==null?(void_?"<gray>est tombé dans le vide.</gray>":"<gray>est mort.</gray>")
            :(void_?"<gray>a été poussé dans le vide par</gray> ":"<gray>a été tué par</gray> ")+colored(killer)+"<gray>.</gray>";
        broadcast(colored(id)+" "+how+(finalKill?" <dark_red><bold>ÉLIMINÉ</bold></dark_red>":""));
        if(killer!=null){Player k=Bukkit.getPlayer(killer);if(k!=null){Text.sound(k,finalKill?Sound.ENTITY_PLAYER_LEVELUP:Sound.ENTITY_EXPERIENCE_ORB_PICKUP,1f);Text.actionBar(k,"<green>+1 kill</green> <gray>sur</gray> "+colored(id));}}
        Map<String,Object> death=new HashMap<>(Map.of("player",id.toString(),"eliminated",finalKill,"void",void_,"drops",loot.stream().map(i->i.getType().name()+":"+i.getAmount()).toList()));
        if(killer!=null)death.put("killer",killer.toString());
        plugin.event("player_death",death,false);
        checkWin();
    }
    @EventHandler public void respawn(PlayerRespawnEvent e) {
        Player p=e.getPlayer();if(!sides.containsKey(p.getUniqueId()))return;
        e.setRespawnLocation(eliminated.contains(p.getUniqueId())?mid():Optional.ofNullable(respawnPoint(side(p))).orElse(mid()));
        // Hidden before the body is sent again, so the others never see it, not even for one tick.
        if(state.equals("running")&&!eliminated.contains(p.getUniqueId())){respawning.add(p.getUniqueId());for(Player other:Bukkit.getOnlinePlayers())if(!other.equals(p))other.hidePlayer(plugin,p);}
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
                reveal(p);p.teleport(at);p.setGameMode(GameMode.SURVIVAL);equip(p);p.clearTitle();
            },delay*20L);
        });
    }
    boolean concealed(Player p){return respawning.contains(p.getUniqueId());}
    private void conceal(Player p) {
        respawning.add(p.getUniqueId());
        p.setGameMode(GameMode.ADVENTURE);p.setInvulnerable(true);p.setCollidable(false);
        for(Player other:Bukkit.getOnlinePlayers())if(!other.equals(p))other.hidePlayer(plugin,p);
    }
    private void reveal(Player p) {
        respawning.remove(p.getUniqueId());
        p.setInvulnerable(false);p.setCollidable(true);
        for(Player other:Bukkit.getOnlinePlayers())other.showPlayer(plugin,p);
    }
    /** A team loses the round once it has no active bed and no player left standing (or no member at all). */
    private void checkWin() {
        if(!state.equals("running"))return;
        boolean[] lost=new boolean[2];
        for(int side=0;side<2;side++){int team=side;
            boolean members=sides.entrySet().stream().anyMatch(e->e.getValue()==team&&member(e.getKey()));
            boolean standing=sides.entrySet().stream().anyMatch(e->e.getValue()==team&&!eliminated.contains(e.getKey()));
            lost[side]=!members||(activeBeds(side)==0&&!standing);}
        if(!lost[0]&&!lost[1])return;
        if(lost[0]&&lost[1]){abort("draw");return;}
        int winner=lost[0]?1:0;roundWins[winner]++;
        boolean deserted=sides.entrySet().stream().noneMatch(e->e.getValue()==1-winner&&member(e.getKey()));
        if(rounds())plugin.event("round_finished",Map.of("round",round,"winner",winner,"score",List.of(roundWins[0],roundWins[1]),"seconds",elapsed),false);
        if(roundWins[winner]>=bestOf/2+1||deserted){finish(winner);return;}
        state="round_end";roundEnd=Math.max(1,value("round_end_seconds"));
        broadcast("<gold><bold>Manche "+round+" pour l’équipe</bold></gold> "+Text.side(winner)+" <gray>— score</gray> <light_purple>"+roundWins[1]+"</light_purple> <gray>-</gray> <gold>"+roundWins[0]+"</gold>");
        for(Player p:Bukkit.getOnlinePlayers()){Integer side=sides.get(p.getUniqueId());if(side==null)continue;
            Text.title(p,side==winner?"<gold><bold>MANCHE GAGNÉE":"<red><bold>MANCHE PERDUE","<light_purple>"+roundWins[1]+"</light_purple> <gray>-</gray> <gold>"+roundWins[0],5,60,10);}
    }
    /** Back to the initial map: placed blocks, loose entities, beds, health, inventories and timers. */
    /** A best of 1 is a plain game: no round number, score or round events anywhere. */
    private boolean rounds(){return bestOf>1;}
    private void resetRound() {
        round++;
        for(String k:placed){String[] c=k.split(":");plugin.world.getBlockAt(Integer.parseInt(c[0]),Integer.parseInt(c[1]),Integer.parseInt(c[2])).setType(Material.AIR,false);}
        placed.clear();
        for(var block:mined.entrySet()){String[] c=block.getKey().split(":");plugin.world.getBlockAt(Integer.parseInt(c[0]),Integer.parseInt(c[1]),Integer.parseInt(c[2])).setBlockData(block.getValue(),false);}
        mined.clear();
        for(UUID id:new ArrayList<>(respawning)){Player p=Bukkit.getPlayer(id);if(p!=null)reveal(p);}
        for(Entity entity:plugin.world.getEntities())
            if(entity instanceof Item||entity instanceof TNTPrimed||entity instanceof Projectile||entity instanceof FallingBlock)entity.remove();
        for(BedState b:beds){b.active=true;placeBed(b);}
        maxHealth[0]=maxHealth[1]=20;
        eliminated.clear();eliminated.addAll(forfeited);
        spawned.clear();destroyedBeds[0]=destroyedBeds[1]=0;pearls.clear();lastAttacker.clear();lastHit.clear();fellInVoid.clear();genTicks.clear();motions.clear();
        elapsed=0;generatorTicks=0;countdown=5;state="countdown";
        for(UUID id:sides.keySet()){Player p=Bukkit.getPlayer(id);if(p==null||!member(id))continue;
            p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);setMaxHealth(p,20);p.setHealth(20);
            p.setGameMode(GameMode.ADVENTURE);p.teleport(spawn(sides.get(id)));}
        plugin.event("round_reset",Map.of("round",round),false);
    }
    private void finish(int winner) {
        state="finished";
        result=new JsonObject();result.addProperty("match",plugin.config.get("id").getAsString());result.addProperty("winner",winner);
        JsonObject scores=new JsonObject();stats.forEach((id,s)->{JsonObject score=new JsonObject();score.addProperty("kills",s[0]);score.addProperty("deaths",s[1]);score.addProperty("beds",s[2]);scores.add(id.toString(),score);});result.add("stats",scores);
        postGame=value("post_game_seconds");
        broadcast("<gold><bold>Victoire de l’équipe</bold></gold> "+Text.side(winner)+" <gold><bold>!</bold></gold> <gray>"+(rounds()?"("+roundWins[winner]+" - "+roundWins[1-winner]+") ":"")
            +"Retour au spawn dans "+Text.clock(postGame)+", ou avec le lit de ta barre.</gray>");
        for(UUID id:new ArrayList<>(respawning)){Player p=Bukkit.getPlayer(id);if(p!=null)reveal(p);}
        // A player killed by the last blow is still inside its death event. Healing it here made the server refuse its
        // respawn (only a player without health respawns), and the server empties its inventory after the event: no
        // item until a reconnection. Its respawn, requested at once by the client, sets the after-game state.
        for(Player p:Bukkit.getOnlinePlayers())if(sides.containsKey(p.getUniqueId())&&!p.isDead())afterGame(p);
        for(Player p:Bukkit.getOnlinePlayers()) {
            Integer side=sides.get(p.getUniqueId());if(side==null)continue;
            if(side==winner){Text.title(p,"<gold><bold>VICTOIRE !","<gray>Bien joué",5,70,15);Text.sound(p,Sound.UI_TOAST_CHALLENGE_COMPLETE,1f);}
            else{Text.title(p,"<red><bold>DÉFAITE","<gray>Ce sera pour la prochaine",5,70,15);Text.sound(p,Sound.ENTITY_VILLAGER_NO,0.8f);}
        }
        plugin.event("game_finished",Map.of("winner",winner,"seconds",elapsed,"rounds",List.of(roundWins[0],roundWins[1])),false);
        Bukkit.getScheduler().runTaskLater(plugin,this::submit,60);
    }
    /** After the result: free flight, no PvP (damage needs playing()), an empty inventory and the item back to the spawn. */
    private void afterGame(Player p) {
        p.setGameMode(GameMode.SURVIVAL);p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);
        p.setHealth(Objects.requireNonNull(p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)).getValue());p.setFoodLevel(20);p.setFireTicks(0);
        p.getActivePotionEffects().forEach(effect->p.removePotionEffect(effect.getType()));
        p.getInventory().setItem(4,RushItems.leaveItem());p.getInventory().setHeldItemSlot(4);
        if(plugin.moderation.isAdmin(p)){p.getInventory().setItem(2,RushItems.rematchItem());p.getInventory().setItem(6,RushItems.endGameItem());}
        p.setAllowFlight(true);p.setFlying(!p.isOnGround());
        plugin.resync(p); // No respawn here to resend the inventory: clear any ghost item left on the client.
    }
    private void abort(String reason){state="finished";abortReason=reason;
        if(reason.startsWith("draw"))for(Player p:Bukkit.getOnlinePlayers())Text.title(p,"<yellow><bold>MATCH NUL","<gray>Aucun point attribué",5,60,10);
        submit();}
    private void submit() {
        if(sending)return;sending=true;
        JsonObject payload=result;
        if(abortReason!=null){payload=new JsonObject();payload.addProperty("match",plugin.config.get("id").getAsString());payload.addProperty("reason",abortReason);}
        plugin.api.post(abortReason==null?"/result":"/abort",payload,r->plugin.event("result_acknowledged",Map.of(),false),error->{sending=false;plugin.getLogger().warning("Résultat en attente : "+error);});
    }
    /** Chat prefix for a participant (team color, gray when eliminated). */
    String chatName(Player p) {
        Integer side=sides.get(p.getUniqueId());
        if(side==null)return spectators.contains(p.getUniqueId())?"<aqua>[Staff]</aqua> <white>"+p.getName():"<gray>"+p.getName();
        return eliminated.contains(p.getUniqueId())?"<dark_gray>[Éliminé] <gray>"+p.getName():(side==0?"<gold>[Orange] ":"<light_purple>[Rose] ")+p.getName();
    }
}
