package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftPlayer;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.block.*;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.logging.*;
import java.util.stream.Collectors;

/** Entry point: the same plugin runs the lobby, a game (match) or the map editor (editor). */
public final class RushPlugin extends JavaPlugin implements Listener {
    JsonObject config;
    Api api;
    Arena arena;
    Editor editor;
    Menus menus;
    RushItems items;
    Hud hud;
    Moderation moderation;
    World world;
    private Logger events;
    private FileHandler handler;
    private static final Set<String> GAME_COMMANDS=new HashSet<>(Arrays.asList("leave","endgame","rematch","status","leaderboard","friend","admin","spec","vanish","freeze","kick","ban","unban","mute","unmute","warn","history","report","sc","staff"));

    boolean lobby(){return arena==null&&editor==null;}

    /** Event fields in order, from key/value pairs. */
    static Map<String,Object> fields(Object... pairs) {
        Map<String,Object> out=new LinkedHashMap<>();
        for(int i=0;i+1<pairs.length;i+=2)out.put(String.valueOf(pairs[i]),pairs[i+1]);
        return out;
    }
    /** Latency the server measured, in milliseconds. */
    static int ping(Player p){return ((CraftPlayer)p).getHandle().ping;}

    @Override public void onEnable() {
        try {
            config=new JsonParser().parse(new String(Files.readAllBytes(getDataFolder().toPath().resolve("instance.json")),StandardCharsets.UTF_8)).getAsJsonObject();
            events=Logger.getLogger("rush.events."+config.get("id").getAsString()); events.setUseParentHandlers(false);
            handler=new FileHandler(getDataFolder()+"/events-%g.jsonl",10_000_000,5,true);
            handler.setFormatter(new java.util.logging.Formatter(){public String format(LogRecord r){return r.getMessage()+"\n";}});
            events.addHandler(handler);
            items=new RushItems(this);
            api=new Api(this); menus=new Menus(this); hud=new Hud(this); moderation=new Moderation(this);
            getServer().getPluginManager().registerEvents(this,this);
            getServer().getPluginManager().registerEvents(menus,this);
            getServer().getPluginManager().registerEvents(items,this);
            getServer().getPluginManager().registerEvents(moderation,this);
            // onEnable runs before the default world is created for STARTUP plugins.
            Bukkit.getScheduler().runTask(this,()-> {
                world=Bukkit.getWorlds().get(0);
                world.setGameRuleValue("doDaylightCycle","false");
                world.setGameRuleValue("doMobSpawning","false");
                world.setGameRuleValue("keepInventory","false");
                world.setGameRuleValue("announcePlayerAchievements","false");
                world.setTime(6000); world.setStorm(false); world.setThundering(false);
                world.getWorldBorder().setCenter(0,0); world.getWorldBorder().setSize(180);
                if(config.has("editor")&&!config.get("editor").isJsonNull()) {
                    // The editor keeps autosave on: its world is the work in progress.
                    editor=new Editor(this);
                    getServer().getPluginManager().registerEvents(editor,this);
                    editor.build();
                } else {
                    world.setAutoSave(false); // Lobby and games are rebuilt on every start: saving only costs I/O.
                    if(!config.get("match").isJsonNull()) {
                        world.setTime(18000); // Games are always played at midnight; the daylight cycle is off.
                        arena=new Arena(this);
                        getServer().getPluginManager().registerEvents(arena,this);
                        arena.build();
                    } else {
                        // Smooth stone (double slab, data 8) and polished andesite (stone, data 6), cobblestone wall.
                        for(int x=-12;x<=12;x++) for(int z=-12;z<=12;z++) {
                            boolean even=(x+z)%2==0;
                            world.getBlockAt(x,64,z).setTypeIdAndData(even?Material.DOUBLE_STEP.getId():Material.STONE.getId(),(byte)(even?8:6),false);
                        }
                        for(int x=-12;x<=12;x++)for(int z=-12;z<=12;z++)if(Math.abs(x)==12||Math.abs(z)==12)world.getBlockAt(x,65,z).setType(Material.COBBLE_WALL,false);
                        world.setSpawnLocation(0,65,0);
                        hud.start();
                    }
                }
                moderation.start();
                event("server_ready",fields("instance",config.get("id").getAsString()),false);
                getLogger().info("RUSH_READY");
            });
        } catch(Exception e) { throw new IllegalStateException("Configuration Rush invalide",e); }
    }

    /** Empty world: maps are copied in or built by the plugin. A fixed spawn skips the vanilla search for land. */
    @Override public ChunkGenerator getDefaultWorldGenerator(String worldName,String id) {
        return new ChunkGenerator() {
            @Override public ChunkData generateChunkData(World world,Random random,int x,int z,BiomeGrid biome){return createChunkData(world);}
            @Override public boolean canSpawn(World world,int x,int z){return true;}
            @Override public Location getFixedSpawnLocation(World world,Random random){return new Location(world,0.5,65,0.5);}
            @Override public List<BlockPopulator> getDefaultPopulators(World world){return new ArrayList<>();}
        };
    }

    @SuppressWarnings("deprecation")
    void event(String type,Map<String,?> fields,boolean diagnostic) {
        if(diagnostic && !config.get("diagnostic").getAsBoolean()) return;
        Map<String,Object> data=new LinkedHashMap<>(); data.put("time",java.time.Instant.now().toString()); data.put("event",type);
        data.put("instance",config.get("id").getAsString()); data.putAll(fields); events.info(new Gson().toJson(data));
    }

    void combat(Player p) {
        AttributeInstance attack=p.getAttribute(Attribute.GENERIC_ATTACK_SPEED);
        if(attack!=null) attack.setBaseValue(config.getAsJsonObject("pvp").get("attack_speed").getAsDouble());
        p.setMaximumNoDamageTicks(config.getAsJsonObject("pvp").get("hurt_ticks").getAsInt());
        p.setFoodLevel(20); p.setSaturation(20);
    }

    // ------------------------------------------------------------------ lobby
    @EventHandler public void join(PlayerJoinEvent e) {
        Player p=e.getPlayer(); combat(p); e.setJoinMessage(null);
        if(!lobby())return;
        p.getInventory().clear(); p.setGameMode(GameMode.ADVENTURE); p.teleport(new Location(world,0.5,65,0.5));
        p.getInventory().setItem(4,Menus.icon(Material.COMPASS,"<gold><bold>Menu Rush</bold></gold> <gray>(clic droit)","<gray>Jouer, équipe, amis, classements."));
        hud.join(p);
        Text.title(p,"<gold><bold>RUSH</bold></gold>","<gray>MDT 1v1 • 2v2 • 3v3 • 4v4 • 5v5",10,40,15);
        Text.send(p,"<gray>Bienvenue,</gray> <yellow>"+p.getName()+"</yellow><gray> !</gray> "
            +"<click:run_command:'/rush'><hover:show_text:\"<gray>Ouvrir le menu\"><gold><bold>[Menu]</bold></gold></hover></click> "
            +"<click:run_command:'/rush 1v1'><hover:show_text:\"<gray>Rejoindre la file 1v1\"><green><bold>[Jouer 1v1]</bold></green></hover></click> "
            +"<click:run_command:'/rush entrainement'><hover:show_text:\"<gray>S’entraîner aux sauts TNT, seul ou avec ton équipe\"><red><bold>[Entraînement TNT]</bold></red></hover></click> "
            +"<click:run_command:'/leaderboard'><hover:show_text:\"<gray>Top 10 global\"><yellow><bold>[Classement]</bold></yellow></hover></click>");
    }
    @EventHandler public void quit(PlayerQuitEvent e) { e.setQuitMessage(null); if(lobby())hud.quit(e.getPlayer()); }
    /** Hunger only applies to players taking part in a running game (not training); the Tavernier sells steaks. */
    @EventHandler public void hunger(FoodLevelChangeEvent e) {
        if(arena==null || arena.training() || !(e.getEntity() instanceof Player) || !arena.playing((Player)e.getEntity())) e.setCancelled(true);
    }
    @EventHandler public void lobbyDamage(EntityDamageEvent e) { if((lobby()||editor!=null) && e.getEntity() instanceof Player) e.setCancelled(true); }
    @EventHandler public void lobbyBreak(BlockBreakEvent e) { if(lobby())e.setCancelled(true); }
    @EventHandler public void lobbyPlace(BlockPlaceEvent e) { if(lobby())e.setCancelled(true); }
    @EventHandler public void lobbyMove(PlayerMoveEvent e) {
        if(lobby() && e.getTo().getY()<60) e.getPlayer().teleport(new Location(world,0.5,65,0.5));
    }
    @EventHandler public void use(PlayerInteractEvent e) {
        if(lobby() && e.getItem()!=null && e.getItem().getType()==Material.COMPASS) {e.setCancelled(true);menus.main(e.getPlayer());}
    }
    @EventHandler public void drop(PlayerDropItemEvent e) { if(lobby())e.setCancelled(true); }
    /** 1.9 has no weather game rule: rain never starts. */
    @EventHandler public void weather(WeatherChangeEvent e) { if(e.toWeatherState())e.setCancelled(true); }
    /** No achievement popups (opening the inventory, picking up wood...). */
    @EventHandler public void achievement(PlayerAchievementAwardedEvent e) { e.setCancelled(true); }
    private final Set<UUID> resyncs=new HashSet<>();
    /** Full inventory resend on the next tick, at most once per tick and player. */
    void resync(Player p) {
        if(resyncs.add(p.getUniqueId()))Bukkit.getScheduler().runTask(this,()->{resyncs.remove(p.getUniqueId());if(p.isOnline())p.updateInventory();});
    }

    /** Chat: role and Elo in the lobby, team color in games. Player text is never parsed as markup. */
    @EventHandler(ignoreCancelled=true) public void chat(AsyncPlayerChatEvent e) {
        Player sender=e.getPlayer();
        String prefix;
        if(arena!=null) prefix=arena.chatName(sender);
        else if(editor!=null) prefix="<aqua>[Éditeur]</aqua> <white>"+sender.getName();
        else {
            JsonObject pr=hud.profile(sender);
            prefix=pr==null?"<white>"+sender.getName():Hud.rolePrefix(pr.get("role").getAsString())+"<white>"+sender.getName()+"</white> <dark_gray>[</dark_gray><gold>"+pr.get("rating").getAsInt()+"</gold><dark_gray>]</dark_gray>";
        }
        e.setFormat(Text.legacy(prefix).replace("%","%%")+" §8» §f%2$s");
    }

    // ------------------------------------------------------------------ commands
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args) {
        if(!(sender instanceof Player)) {sender.sendMessage("Administration : python3 -m orchestrator.cli");return true;}
        Player p=(Player)sender;
        String action=cmd.getName();
        if(action.equals("map")&&editor!=null){editor.command(p,args);return true;}
        if(action.equals("invsee")||action.equals("goto")) {
            if(args.length!=1){Text.error(p,"/"+action+" <pseudo>");return true;}
            if(action.equals("invsee"))moderation.invsee(p,args[0]);else moderation.goTo(p,args[0]);
            return true;
        }
        if(action.equals("staff")&&args.length==0){moderation.menu(p);return true;}
        if(action.equals("map")&&args.length==0&&lobby()){menus.maps(p);return true;}
        if(action.equals("rush")) {
            if(args.length==0) {if(lobby())menus.main(p);else Text.error(p,"Le menu est disponible au lobby");return true;}
            action=args[0]; args=Arrays.copyOfRange(args,1,args.length);
            if(RushItems.MODES.contains(action)) {args=new String[]{action};action="queue";}
            if(action.equals("entrainement")) action="training";
        }
        if(action.equals("friend")&&args.length==0&&lobby()){menus.friends(p);return true;}
        if(action.equals("team")&&args.length==0&&lobby()){menus.team(p);return true;}
        if(action.equals("private")&&args.length==0&&lobby()){menus.privateMenu(p);return true;}
        if(!lobby() && !GAME_COMMANDS.contains(action)) {Text.error(p,"Commande indisponible ici : /rush leave pour revenir au lobby");return true;}
        String finalAction=action;
        api.command(p,action,args,result->{
            Text.ok(p,result.get("message").getAsString());
            if(result.has("lines")) for(JsonElement line:result.getAsJsonArray("lines"))Text.chat(p,"  "+line.getAsString());
            if(finalAction.equals("leave") && arena!=null) arena.forfeit(p);
        });
        return true;
    }

    private static List<String> online(){return Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList());}

    @Override public List<String> onTabComplete(CommandSender s,Command cmd,String label,String[] args) {
        List<String> choices;
        if(args.length==1) {
            switch(cmd.getName()) {
                case "rush": choices=Arrays.asList("1v1","2v2","3v3","4v4","5v5","entrainement","leave","status","admin","endgame","rematch");break;
                case "team": choices=Arrays.asList("invite","accept","deny","kick","leave","list");break;
                case "friend": choices=Arrays.asList("add","accept","deny","remove","list");break;
                case "private": choices=Arrays.asList("create","join","invite","start","list");break;
                case "leaderboard": choices=Arrays.asList("global","1v1","2v2","3v3","4v4","5v5");break;
                case "kick": case "ban": case "unban": case "mute": case "unmute": case "warn": case "freeze": case "history": case "report":
                case "invsee": case "goto": case "spec": choices=online();break;
                case "map": choices=editor!=null?Arrays.asList("spawn","lit","tp","ile","pnj","gen","bordure","hauteur","vide","info","save","quitter")
                    :Arrays.asList("list","create","edit","enable","disable","modes","delete");break;
                default: choices=Collections.emptyList();
            }
        } else if(args.length==2) {
            switch(cmd.getName()+" "+args[0]) {
                case "private create": choices=RushItems.MODES;break;
                case "team invite": case "team accept": case "team deny": case "team kick": case "friend add": case "friend accept":
                case "friend deny": case "friend remove": case "private invite": choices=online();break;
                case "map spawn": case "map lit": case "map tp": choices=Arrays.asList("orange","rose");break;
                case "map pnj": choices=Arrays.asList("blocs","armes","armures","equipement","deplacer","supprimer","boutique");break;
                case "map gen": choices=Arrays.asList("bronze","fer","or","supprimer");break;
                case "map bordure": choices=Arrays.asList("centre","100","180","300");break;
                default: choices=Collections.emptyList();
            }
        }
        else if(args.length==3&&cmd.getName().equals("map")&&args[0].equals("pnj")) choices=args[1].equals("boutique")?GameMap.SHOPS:Arrays.asList("orange","rose");
        else if(args.length==3&&cmd.getName().equals("map")&&args[0].equals("create")) choices=Arrays.asList("classic","vide");
        else choices=Collections.emptyList();
        String typed=args.length==0?"":args[args.length-1].toLowerCase(Locale.ROOT);
        return choices.stream().filter(v->v.toLowerCase(Locale.ROOT).startsWith(typed)).collect(Collectors.toList());
    }
    @Override public void onDisable(){if(arena!=null)arena.disable();if(editor!=null)editor.disable();if(api!=null)api.close();if(handler!=null){events.removeHandler(handler);handler.close();}}
}
