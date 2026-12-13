package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.Scoreboard;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Map editor instance (admins only): creative building plus placement of spawns, beds, shop NPCs,
 * generators and limits. Nothing is written to the map catalogue until "Enregistrer".
 *
 * The island template lives in a separate void world: one island of the map is copied there (blocks
 * and NPCs, its bed at 0,64,0), the admin arranges its NPCs, then "Appliquer" copies them on every
 * island of the map, turned by the orientation of each bed. Blocks built in the template are never saved.
 *
 * 1.9 cannot keep an entity out of the world files: markers are removed before every save (a dead
 * entity is not written) and spawned again on the next tick, and their chunks stay loaded.
 */
final class Editor implements Listener {
    private static final List<String> SIDES=Collections.unmodifiableList(Arrays.asList("orange","rose"));
    private static final String TEMPLATE_WORLD="ile_modele";
    private static final int TEMPLATE_Y=64;
    private final RushPlugin plugin;
    final GameMap map;
    private final Map<UUID,GameMap.Npc> npcMarkers=new HashMap<>();
    private final Map<Entity,Location> anchors=new HashMap<>();
    private final List<Entity> markers=new ArrayList<>();
    private final Set<String> kept=new HashSet<>();
    private final Map<UUID,Sidebar> sidebars=new HashMap<>();
    private GameMap.Npc selected;
    private boolean dirty, saving;
    private World template;
    /** Orientation of the template bed (that of the island it was copied from) and its NPCs, in template coordinates. */
    private String templateFacing;
    private String templateSource;
    private final List<GameMap.Npc> templateNpcs=new ArrayList<>();
    /** Where each admin stood on the map before opening the template. */
    private final Map<UUID,Location> returns=new HashMap<>();

    Editor(RushPlugin plugin) {
        this.plugin=plugin;
        map=GameMap.parse(plugin.config.getAsJsonObject("editor").getAsJsonObject("map"));
    }

    void build() {
        if(map.layout!=null)Layout.generate(plugin.world,map); // Never saved yet: start from its template.
        border();
        refresh();
        Bukkit.getScheduler().runTaskTimer(plugin,this::hud,20,20);
        Bukkit.getScheduler().runTaskTimer(plugin,this::anchor,5,5);
    }
    void disable(){removeMarkers();}
    private void border(){plugin.world.getWorldBorder().setCenter(map.borderX,map.borderZ);plugin.world.getWorldBorder().setSize(map.borderSize);}
    private void changed(){dirty=true;refresh();}

    // ------------------------------------------------------------------ markers
    private void removeMarkers(){for(Entity m:markers)m.remove();markers.clear();npcMarkers.clear();anchors.clear();}
    private void refresh() {
        removeMarkers();
        for(GameMap.Npc npc:map.npcs)npcMarker(plugin.world,npc);
        if(template!=null) {
            for(GameMap.Npc npc:templateNpcs)npcMarker(template,npc);
            label(new Location(template,0.5,TEMPLATE_Y+0.6,0.5),"<white><bold>♥ Lit de référence</bold> <gray>("+templateSource+")",null);
        }
        for(GameMap.Gen gen:map.generators) {
            int team=map.spawnTeam(gen);
            label(new Location(plugin.world,gen.x,gen.y-0.5,gen.z),"<gold>⛃ Générateur"+(team>=0?" <"+Text.sideColor(team)+">(spawn "+SIDES.get(team)+" : diamant + bonus lits)":""),
                new ItemStack(team>=0?Material.DIAMOND_BLOCK:Material.HOPPER));
        }
        for(int side=0;side<2;side++)
            if(map.spawns[side]!=null)label(map.spawn(plugin.world,side),"<"+Text.sideColor(side)+"><bold>⚑ Départ "+SIDES.get(side),new ItemStack(Material.WOOL,1,(short)(side==0?1:6)));
        for(GameMap.Bed bed:map.beds) {
            label(map.foot(plugin.world,bed).getLocation().add(0.5,0.6,0.5),"<"+Text.sideColor(bed.owner)+"><bold>♥ "+GameMap.bedLabel(bed),null);
            if(bed.main())label(GameMap.location(plugin.world,bed.spawn),"<"+Text.sideColor(bed.owner)+">↺ Réapparition "+SIDES.get(bed.owner),null);
        }
    }
    /** Dead markers are not written: drop them before any save, put them back right after. */
    @EventHandler public void saving(WorldSaveEvent e) {
        if(markers.isEmpty())return;
        removeMarkers();
        Bukkit.getScheduler().runTask(plugin,this::refresh);
    }
    /** An unloaded chunk is written with its entities: marker chunks stay loaded while editing. */
    private static String chunkKey(World w,int cx,int cz){return w.getName()+"/"+cx+"/"+cz;}
    private void keep(Location at) {
        int cx=at.getBlockX()>>4,cz=at.getBlockZ()>>4;
        at.getWorld().loadChunk(cx,cz);
        kept.add(chunkKey(at.getWorld(),cx,cz));
    }
    @EventHandler public void unload(ChunkUnloadEvent e) {
        if(kept.contains(chunkKey(e.getWorld(),e.getChunk().getX(),e.getChunk().getZ())))e.setCancelled(true);
    }
    /** Shop villagers have no AI but 1.9 still lets them be pushed or fall: they are kept in place. */
    private void anchor() {
        for(Map.Entry<Entity,Location> entry:anchors.entrySet()) {
            Entity entity=entry.getKey();Location to=entry.getValue();
            if(entity.isValid()&&entity.getLocation().distanceSquared(to)>0.0025){entity.teleport(to);entity.setVelocity(new org.bukkit.util.Vector());}
        }
    }
    private void npcMarker(World world,GameMap.Npc npc) {
        Location at=new Location(world,npc.x,npc.y,npc.z,(float)npc.yaw,0);
        keep(at);
        Villager v=Arena.npc(at,npc.shop,"<yellow><bold>"+GameMap.shopLabel(npc.shop)+"</bold></yellow> <gray>• clic droit : sélectionner");
        v.setGlowing(npc==selected); // Not invulnerable: hitting a marker selects it.
        markers.add(v);npcMarkers.put(v.getUniqueId(),npc);anchors.put(v,at);
    }
    private void label(Location at,String text,ItemStack helmet) {
        keep(at);
        ArmorStand a=at.getWorld().spawn(at,ArmorStand.class);
        a.setGravity(false);a.setBasePlate(false);a.setSmall(true);
        a.setCustomName(Text.legacy(text));a.setCustomNameVisible(true);
        if(helmet==null){a.setVisible(false);a.setMarker(true);}else a.setHelmet(helmet);
        markers.add(a);
    }

    // ------------------------------------------------------------------ HUD
    private void hud() {
        for(Player p:Bukkit.getOnlinePlayers()) {
            Sidebar side=sidebars.get(p.getUniqueId());if(side==null)continue;
            List<String> lines=new ArrayList<>();
            if(inTemplate(p)) {
                lines.add("<aqua><bold>ÎLE MODÈLE");
                lines.add("<gray>Copiée depuis : <white>"+templateSource);
                lines.add("<gray>Lit orienté : <white>"+templateFacing);
                lines.add("<gray>PNJ : <white>"+templateNpcs.size());
                lines.add("");
                lines.add("<gray>Place les PNJ comme sur");
                lines.add("<gray>chaque île de la map.");
                lines.add("<dark_gray>Les blocs posés ici");
                lines.add("<dark_gray>ne sont pas enregistrés.");
                lines.add("");
                lines.add("<aqua>L’étoile : <green>Appliquer</green> <gray>ou</gray> <red>Revenir");
                side.update(lines);
                if(selected!=null)Text.actionBar(p,"<yellow>PNJ sélectionné :</yellow> <white>"+GameMap.shopLabel(selected.shop)+"</white> <dark_gray>•</dark_gray> <gray>/map pnj deplacer | supprimer");
                continue;
            }
            lines.add("<gray>Map : <gold>"+map.name);
            lines.add(dirty?"<yellow>● Modifications non enregistrées":"<green>✔ Enregistrée");
            lines.add("");
            for(int s=0;s<2;s++){int side_=s;
                lines.add("<"+Text.sideColor(s)+">Spawn "+SIDES.get(s)+"</"+Text.sideColor(s)+"> "+(map.beds.stream().anyMatch(b->b.main()&&b.owner==side_)?"<green>✔":"<red>✘"));}
            lines.add("<gray>Îles (lits) : <white>"+map.beds.size()+"</white> <gray>PNJ : <white>"+map.npcs.size());
            lines.add("<gray>Générateurs : <white>"+map.generators.size());
            GameMap.Bed here=map.islandOf(p.getLocation().getX(),p.getLocation().getZ());
            lines.add(here==null?"<dark_gray>Hors île":"<gray>Ici : <white>"+GameMap.bedLabel(here)+"</white> <gray>("+islandNpcs(here).size()+" PNJ)");
            lines.add("");
            lines.add("<gray>Construction : <white>"+map.minY+" → "+map.maxY);
            lines.add("<gray>Vide : <white>y < "+map.voidY+" <gray>Bordure : <white>"+(int)map.borderSize);
            lines.add("");
            lines.add("<aqua>/map <gray>ou l’étoile : menu");
            side.update(lines);
            if(selected!=null)Text.actionBar(p,"<yellow>PNJ sélectionné :</yellow> <white>"+GameMap.shopLabel(selected.shop)+"</white> <dark_gray>•</dark_gray> <gray>/map pnj deplacer | supprimer");
        }
    }

    // ------------------------------------------------------------------ players
    @EventHandler public void join(PlayerJoinEvent e) {
        Player p=e.getPlayer();
        Scoreboard board=Bukkit.getScoreboardManager().getNewScoreboard();p.setScoreboard(board);
        sidebars.put(p.getUniqueId(),new Sidebar(board,"<aqua><bold>ÉDITEUR</bold></aqua>"));
        p.setGameMode(GameMode.CREATIVE);p.setAllowFlight(true);p.setFlying(true);
        JsonObject editor=plugin.config.getAsJsonObject("editor");
        Player other=Bukkit.getOnlinePlayers().stream().filter(o->!o.equals(p)).findFirst().orElse(null);
        if(other!=null){p.teleport(other.getLocation());Text.send(other,"<aqua>"+p.getName()+"</aqua> <gray>a rejoint l’éditeur.</gray>");} // Joining an editor in use: next to the admin already there.
        else if(editor.has("position")&&editor.get("position").isJsonArray()){JsonArray a=editor.getAsJsonArray("position"); // Back where the admin saved.
            p.teleport(new Location(plugin.world,a.get(0).getAsDouble(),a.get(1).getAsDouble(),a.get(2).getAsDouble(),a.get(3).getAsFloat(),a.get(4).getAsFloat()));}
        else p.teleport(map.spawns[0]!=null?map.spawn(plugin.world,0):new Location(plugin.world,0.5,66,0.5));
        p.getInventory().setItem(8,Menus.icon(Material.NETHER_STAR,"<aqua><bold>Menu éditeur","<gray>Clic droit : ouvrir"));
        p.setPlayerListName(Text.legacy("<red><bold>ADMIN</bold></red> <white>"+p.getName()+"</white> <dark_gray>• éditeur"));
        p.setPlayerListHeaderFooter(Text.mm("\n<aqua><bold>ÉDITEUR DE MAP</bold></aqua>\n<gold>"+map.name+"</gold>\n"),Text.mm("\n<gray>Rien n’est conservé sans</gray> <green>Enregistrer</green><gray>.</gray>\n"));
        Text.title(p,"<aqua><bold>Éditeur","<gold>"+map.name,10,40,10);
        Text.send(p,"<aqua><bold>Éditeur de</bold></aqua> <gold>"+map.name+"</gold><gray> — construis librement en créatif.</gray>");
        Text.chat(p,"  <gray>• Étoile du Nether ou</gray> <white>/map</white> <gray>: lits, PNJ, générateurs, limites.</gray>");
        Text.chat(p,"  <gray>• Chaque lit est une île. Pose-le : des boutons le déclarent</gray> <white>île</white><gray>, ou</gray> <white>spawn orange/rose</white> <gray>depuis le point de réapparition.</gray>");
        Text.chat(p,"  <gray>• PNJ :</gray> <white>Configurer l’île modèle</white> <gray>t’envoie sur une île à part ; une fois réglée, elle est appliquée à toutes les îles selon l’orientation de leur lit.</gray>");
        Text.chat(p,"  <gray>• Un générateur est posé au-dessus de chaque ender chest : bronze, fer, or ; diamant et bonus lits sur les îles de spawn.</gray>");
        Text.chat(p,"  "+button("Enregistrer","/map save","green","Enregistrer sans quitter")+" "+button("Quitter","/map quitter","red","Retour au lobby"));
    }
    @EventHandler public void quit(PlayerQuitEvent e){sidebars.remove(e.getPlayer().getUniqueId());}
    private static String button(String label,String command,String color,String hover) {
        return "<click:run_command:'"+command+"'><hover:show_text:\"<gray>"+hover+"\"><"+color+"><bold>["+label+"]</bold></"+color+"></hover></click>";
    }

    @EventHandler public void use(PlayerInteractEvent e) {
        boolean right=e.getAction()==org.bukkit.event.block.Action.RIGHT_CLICK_AIR||e.getAction()==org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK;
        if(e.getItem()!=null&&e.getItem().getType()==Material.NETHER_STAR&&right){e.setCancelled(true);menu(e.getPlayer());}
    }
    @EventHandler public void selectNpc(PlayerInteractEntityEvent e) {
        GameMap.Npc npc=npcMarkers.get(e.getRightClicked().getUniqueId());
        if(npc==null){if(markers.contains(e.getRightClicked()))e.setCancelled(true);return;}
        e.setCancelled(true);select(e.getPlayer(),npc);
    }
    @EventHandler public void protect(EntityDamageEvent e) {
        if(!markers.contains(e.getEntity()))return;
        e.setCancelled(true);
        GameMap.Npc npc=npcMarkers.get(e.getEntity().getUniqueId());
        if(npc!=null&&e instanceof EntityDamageByEntityEvent&&((EntityDamageByEntityEvent)e).getDamager() instanceof Player)select((Player)((EntityDamageByEntityEvent)e).getDamager(),npc);
    }
    @EventHandler public void stand(PlayerArmorStandManipulateEvent e){if(markers.contains(e.getRightClicked()))e.setCancelled(true);}
    private void select(Player p,GameMap.Npc npc) {
        selected=npc;refresh();Text.click(p);
        Text.send(p,"<yellow>PNJ sélectionné :</yellow> <white>"+GameMap.shopLabel(npc.shop)+"</white> "
            +button("Déplacer ici","/map pnj deplacer","aqua","Vers ta position et ton orientation")+" "+button("Supprimer","/map pnj supprimer","red","Supprimer ce PNJ")
            +" "+button("Boutique suivante","/map pnj boutique "+GameMap.NPC_SHOPS.get((GameMap.NPC_SHOPS.indexOf(npc.shop)+1)%GameMap.NPC_SHOPS.size()),"gold","Changer la catégorie vendue")
            +" "+button("▲ ½","/map pnj hauteur monter","aqua","Monter d’un demi-bloc")+" "+button("▼ ½","/map pnj hauteur descendre","aqua","Descendre d’un demi-bloc (à moitié dans un bloc)"));
    }
    /** Foot of a bed block (1.9 data: facing in bits 0-1, head bit 8), or null. */
    @SuppressWarnings("deprecation")
    static Block bedFoot(Block b) {
        if(b==null||b.getType()!=Material.BED_BLOCK)return null;
        byte data=b.getData();
        return (data&8)==0?b:b.getRelative(Layout.bedFacing(data).getOppositeFace());
    }
    @EventHandler public void place(BlockPlaceEvent e) {
        if(!e.getBlock().getWorld().equals(plugin.world))return; // Template blocks are scratch work.
        dirty=true;
        if(e.getBlockPlaced().getType()==Material.BED_BLOCK)Bukkit.getScheduler().runTask(plugin,()->{
            Block foot=bedFoot(e.getBlockPlaced());if(foot==null)return;
            String at=foot.getX()+" "+foot.getY()+" "+foot.getZ();
            Text.send(e.getPlayer(),"<gray>Lit posé, déclare son île :</gray> "+button("Île","/map lit ile "+at,"white","Île normale : destructible par les deux équipes")
                +" "+button("Spawn orange","/map lit orange "+at,"gold","Île de spawn orange. Ta position devient le départ et la réapparition.")
                +" "+button("Spawn rose","/map lit rose "+at,"light_purple","Île de spawn rose. Ta position devient le départ et la réapparition."));
        });
    }
    @EventHandler public void breakBlock(BlockBreakEvent e) {
        if(!e.getBlock().getWorld().equals(plugin.world)) {
            if(e.getBlock().getType()==Material.BED_BLOCK){e.setCancelled(true);Text.actionBar(e.getPlayer(),"<yellow>Le lit de référence oriente la copie : il reste en place.");}
            return;
        }
        dirty=true;
        GameMap.Bed bed=map.bedOf(e.getBlock());
        if(bed!=null){map.beds.remove(bed);changed();Text.send(e.getPlayer(),"<yellow>Lit "+GameMap.bedLabel(bed)+" retiré de la map.");}
    }
    @EventHandler public void mobs(CreatureSpawnEvent e){if(e.getSpawnReason()!=CreatureSpawnEvent.SpawnReason.CUSTOM)e.setCancelled(true);}

    // ------------------------------------------------------------------ menu
    private String freeIslandId() {
        for(int i=1;;i++){String id="ile_"+i;if(map.beds.stream().noneMatch(x->x.id.equals(id)))return id;}
    }
    private ItemStack heightIcon(boolean has) {
        return Menus.icon(Material.STEP,1,has?"<aqua>Hauteur du PNJ sélectionné : <white>"+String.format(Locale.ROOT,"%.1f",selected.y):"<dark_gray>Aucun PNJ sélectionné",
            "<yellow>Clic gauche : monter d’½ bloc","<yellow>Clic droit : descendre d’½ bloc","<gray>Pour un PNJ à moitié dans un bloc.");
    }
    private static final Material[] SHOP_ICONS={Material.SANDSTONE,Material.IRON_SWORD,Material.IRON_CHESTPLATE,Material.GOLDEN_APPLE};
    private static final int[] SHOP_DATA={2,0,0,0};
    private void templateMenu(Player p) {
        Menus.Gui g=new Menus.Gui(4,"<dark_gray>Éditeur •</dark_gray> <aqua><bold>Île modèle</bold></aqua>");
        g.set(4,Menus.icon(Material.BOOK,"<aqua><bold>Île modèle","<gray>Copiée depuis : <white>"+templateSource,"<gray>PNJ : <white>"+templateNpcs.size(),
            "<gray>Les PNJ placés ici seront copiés sur","<gray>toutes les îles de la map, tournés","<gray>selon l’orientation de chaque lit."),()->{});
        for(int i=0;i<4;i++){String shop=GameMap.SHOPS.get(i);
            g.set(10+i,Menus.icon(SHOP_ICONS[i],SHOP_DATA[i],"<yellow>PNJ "+GameMap.shopLabel(shop)+" ici","<gray>Ta position et ton orientation."),()->run(p,"pnj",shop));}
        g.set(14,Menus.icon(Material.EMERALD,"<yellow>PNJ Marchand (tout) ici","<gray>Ouvre les 4 catégories."),()->run(p,"pnj","tout"));
        boolean has=selected!=null;
        g.set(15,Menus.icon(Material.LEASH,has?"<aqua>Déplacer le PNJ sélectionné ici":"<dark_gray>Aucun PNJ sélectionné","<gray>Clic droit sur un PNJ pour le sélectionner."),()->run(p,"pnj","deplacer"));
        g.set(16,Menus.icon(Material.LAVA_BUCKET,has?"<red>Supprimer le PNJ sélectionné":"<dark_gray>Aucun PNJ sélectionné"),()->run(p,"pnj","supprimer"));
        g.set(22,heightIcon(has),click->run(p,"pnj","hauteur",click.isRightClick()?"descendre":"monter"));
        g.set(29,Menus.icon(Material.EMERALD_BLOCK,"<green><bold>Appliquer à toutes les îles","<gray>"+map.beds.size()+" île(s) : leurs PNJ sont remplacés.","<gray>Les générateurs sont recalculés (ender chests).","<gray>Retour sur la map ensuite."),()->{p.closeInventory();run(p,"ile","appliquer");});
        g.set(33,Menus.icon(Material.WOOD_DOOR,"<red>Revenir sans appliquer","<gray>Les changements de l’île modèle sont perdus."),()->{p.closeInventory();run(p,"ile","retour");});
        g.frame().open(p);
    }
    void menu(Player p) {
        if(inTemplate(p)){templateMenu(p);return;}
        Menus.Gui g=new Menus.Gui(6,"<dark_gray>Éditeur •</dark_gray> <gold><bold>"+map.name+"</bold></gold>");
        List<String> info=new ArrayList<>(Arrays.asList(dirty?"<yellow>● Non enregistrée":"<green>✔ Enregistrée","<gray>PNJ : <white>"+map.npcs.size()+"</white> <dark_gray>|</dark_gray> <gray>Générateurs : <white>"+map.generators.size()));
        for(String problem:problems())info.add("<red>⚠ "+problem);
        g.set(4,Menus.icon(Material.BOOK,"<gold><bold>"+map.name,info.toArray(new String[0])),()->{});
        String hint="<gray>Regarde un lit (6 blocs maximum).";
        g.set(10,Menus.icon(Material.BED,"<white>Île = lit visé",hint,"<gray>Destructible par les deux équipes, sans réapparition."),()->run(p,"lit","ile"));
        g.set(11,Menus.icon(Material.BED,"<gold>Spawn orange = lit visé",hint,"<gray>Ta position devient le départ et la réapparition orange.","<gray>Un seul spawn par équipe : l’ancien redevient une île."),()->run(p,"lit","orange"));
        g.set(12,Menus.icon(Material.BED,"<light_purple>Spawn rose = lit visé",hint,"<gray>Ta position devient le départ et la réapparition rose.","<gray>Un seul spawn par équipe : l’ancien redevient une île."),()->run(p,"lit","rose"));
        g.set(14,Menus.icon(Material.ENDER_PEARL,"<gold>TP spawn orange"),()->run(p,"tp","orange"));
        g.set(15,Menus.icon(Material.ENDER_PEARL,"<light_purple>TP spawn rose"),()->run(p,"tp","rose"));
        for(int i=0;i<4;i++){String shop=GameMap.SHOPS.get(i);
            g.set(19+i,Menus.icon(SHOP_ICONS[i],SHOP_DATA[i],"<yellow>PNJ "+GameMap.shopLabel(shop)+" ici","<gray>Ta position et ton orientation.","<gray>Ouvert aux deux équipes."),()->run(p,"pnj",shop));}
        g.set(23,Menus.icon(Material.EMERALD,"<yellow>PNJ Marchand (tout) ici","<gray>Ouvre les 4 catégories.","<gray>Ouvert aux deux équipes."),()->run(p,"pnj","tout"));
        boolean has=selected!=null;
        g.set(24,Menus.icon(Material.LEASH,has?"<aqua>Déplacer le PNJ sélectionné ici":"<dark_gray>Aucun PNJ sélectionné","<gray>Clic droit sur un PNJ pour le sélectionner."),()->run(p,"pnj","deplacer"));
        g.set(25,Menus.icon(Material.LAVA_BUCKET,has?"<red>Supprimer le PNJ sélectionné":"<dark_gray>Aucun PNJ sélectionné"),()->run(p,"pnj","supprimer"));
        g.set(39,heightIcon(has),click->run(p,"pnj","hauteur",click.isRightClick()?"descendre":"monter"));
        GameMap.Bed here=map.islandOf(p.getLocation().getX(),p.getLocation().getZ());
        g.set(28,Menus.icon(Material.GRASS,"<green><bold>Configurer l’île modèle",
            "<gray>T’envoie sur une copie d’une île, hors de la map :","<white>"+(here!=null?GameMap.bedLabel(here):"le spawn orange (ou le premier lit)"),
            "<gray>Places-y les PNJ puis</gray> <green>Appliquer</green><gray> : ils sont","<gray>copiés sur toutes les îles selon leur lit."),()->{p.closeInventory();run(p,"ile");});
        g.set(29,Menus.icon(Material.ENDER_CHEST,"<yellow>Générateurs = ender chests","<gray>Remplace tous les générateurs par un générateur","<gray>au-dessus de chaque ender chest de la map.","<gray>Bronze, fer, or ; diamant et bonus lits sur les îles de spawn."),()->run(p,"gen","enderchests"));
        g.set(30,Menus.icon(Material.HOPPER,"<yellow>Générateur ici","<gray>À ta position (bronze, fer, or ;","<gray>diamant et bonus lits sur une île de spawn)."),()->run(p,"gen"));
        g.set(31,Menus.icon(Material.BARRIER,"<red>Supprimer le générateur proche","<gray>Dans un rayon de 3 blocs."),()->run(p,"gen","supprimer"));
        g.set(33,Menus.icon(Material.IRON_FENCE,"<gray>Bordure : <white>"+(int)map.borderSize,"<yellow>Clic gauche : +20","<yellow>Clic droit : −20","<yellow>Maj + clic : centrer ici"),
            click->{if(click.isShiftClick())run(p,"bordure","centre");else run(p,"bordure",String.valueOf((int)map.borderSize+(click.isRightClick()?-20:20)));});
        g.set(34,Menus.icon(Material.LADDER,"<gray>Construction : <white>"+map.minY+" → "+map.maxY,"<yellow>Clic gauche : max = ma hauteur","<yellow>Clic droit : min = ma hauteur"),
            click->{int y=p.getLocation().getBlockY();if(click.isRightClick())run(p,"hauteur",String.valueOf(y),String.valueOf(map.maxY));else run(p,"hauteur",String.valueOf(map.minY),String.valueOf(y));});
        g.set(35,Menus.icon(Material.STAINED_CLAY,15,"<gray>Vide : <white>y < "+map.voidY,"<yellow>Clic : vide = ma hauteur"),()->run(p,"vide",String.valueOf(p.getLocation().getBlockY())));
        g.set(48,Menus.icon(Material.EMERALD_BLOCK,"<green><bold>Enregistrer","<gray>Sauvegarde le monde et les réglages.","<gray>Tu restes dans l’éditeur."),()->{p.closeInventory();save(p,false);});
        g.set(49,Menus.icon(Material.WOOD_DOOR,"<gray>Fermer le menu"),()->p.closeInventory());
        g.set(50,Menus.icon(Material.DARK_OAK_DOOR_ITEM,"<red><bold>Quitter l’éditeur",dirty?"<yellow>Modifications non enregistrées !":"<gray>Retour au lobby."),()->{if(dirty)confirmQuit(p);else{p.closeInventory();close(p);}});
        g.frame().open(p);
    }
    private void confirmQuit(Player p) {
        Menus.Gui g=new Menus.Gui(3,"<red><bold>Quitter l’éditeur ?");
        g.set(11,Menus.icon(Material.EMERALD_BLOCK,"<green><bold>Enregistrer et quitter"),()->{p.closeInventory();save(p,true);});
        g.set(13,Menus.icon(Material.ARROW,"<gray>Annuler"),()->menu(p));
        g.set(15,Menus.icon(Material.TNT,"<red><bold>Quitter sans enregistrer","<gray>Les modifications sont perdues."),()->{p.closeInventory();close(p);});
        g.frame().open(p);
    }
    private void run(Player p,String... args){command(p,args);if(p.getOpenInventory().getTopInventory().getHolder() instanceof Menus.Gui)Bukkit.getScheduler().runTask(plugin,()->menu(p));}

    // ------------------------------------------------------------------ commands
    List<String> problems() {
        List<String> out=new ArrayList<>();
        for(int s=0;s<2;s++){int side=s;if(map.spawns[s]==null)out.add("départ "+SIDES.get(s)+" manquant");
            if(map.beds.stream().noneMatch(b->b.main()&&b.owner==side))out.add("lit de spawn "+SIDES.get(s)+" manquant");}
        if(map.generators.isEmpty())out.add("aucun générateur");
        return out;
    }
    private int side(String value){value=teamAlias(value);int s=SIDES.indexOf(value);if(s<0)throw new IllegalArgumentException("Équipe : orange ou rose");return s;}
    private String teamAlias(String value){return value.equals("rouge")?"orange":value.equals("bleu")?"rose":value;}
    /** NPCs of an island: those whose nearest bed (within the island radius) is this one. */
    private List<GameMap.Npc> islandNpcs(GameMap.Bed bed){return map.npcs.stream().filter(n->map.islandOf(n.x,n.z)==bed).collect(Collectors.toList());}

    // ------------------------------------------------------------------ island template
    private boolean inTemplate(Player p){return template!=null&&p.getWorld().equals(template);}
    private World templateWorld() {
        if(template!=null)return template;
        template=new WorldCreator(TEMPLATE_WORLD).generator(plugin.getDefaultWorldGenerator(TEMPLATE_WORLD,null))
            .environment(World.Environment.NORMAL).generateStructures(false).createWorld();
        template.setGameRuleValue("doDaylightCycle","false");template.setGameRuleValue("doMobSpawning","false");
        template.setTime(6000);template.setStorm(false);
        return template;
    }

    /**
     * Opens the template: the island the admin stands on (else the orange spawn, else the first bed)
     * is copied with its NPCs into the template world, its bed foot at (0, 64, 0) and unrotated.
     */
    @SuppressWarnings("deprecation")
    private void enterTemplate(Player p) {
        if(inTemplate(p))throw new IllegalArgumentException("Tu es déjà sur l’île modèle");
        Location at=p.getLocation();
        GameMap.Bed source=map.islandOf(at.getX(),at.getZ());
        if(source==null)source=map.beds.stream().filter(b->b.main()&&b.owner==0).findFirst().orElse(map.beds.isEmpty()?null:map.beds.get(0));
        if(source==null)throw new IllegalArgumentException("Pose et déclare d’abord au moins un lit sur la map");
        World w=templateWorld();
        int r=(int)GameMap.ISLAND_RADIUS,dy=TEMPLATE_Y-source.y;
        int minY=Math.max(Math.max(0,-dy),source.y-16),maxY=Math.min(Math.min(plugin.world.getMaxHeight()-1,plugin.world.getMaxHeight()-1-dy),source.y+24);
        for(int x=-r;x<=r;x++)for(int z=-r;z<=r;z++)for(int y=minY;y<=maxY;y++) {
            Block from=plugin.world.getBlockAt(source.x+x,y,source.z+z),to=w.getBlockAt(x,y+dy,z);
            if(from.getTypeId()!=to.getTypeId()||from.getData()!=to.getData())to.setTypeIdAndData(from.getTypeId(),from.getData(),false);
        }
        templateFacing=source.facing;templateSource=source.id;
        templateNpcs.clear();
        for(GameMap.Npc npc:islandNpcs(source)) {
            GameMap.Npc copy=new GameMap.Npc();copy.x=npc.x-source.x;copy.y=npc.y+dy;copy.z=npc.z-source.z;copy.yaw=npc.yaw;copy.shop=npc.shop;copy.side=-1;
            templateNpcs.add(copy);
        }
        selected=null;
        returns.put(p.getUniqueId(),at);
        boolean onIsland=map.islandOf(at.getX(),at.getZ())==source;
        p.teleport(onIsland?new Location(w,at.getX()-source.x,at.getY()+dy,at.getZ()-source.z,at.getYaw(),at.getPitch()):new Location(w,0.5,TEMPLATE_Y+2,0.5));
        p.setAllowFlight(true);p.setFlying(true);
        refresh();
        Text.send(p,"<aqua><bold>Île modèle</bold></aqua> <gray>(copie de</gray> <white>"+GameMap.bedLabel(source)+"</white><gray>, hors de la map). Place les PNJ comme sur chaque île :</gray>");
        Text.chat(p,"  <gray>ils seront copiés sur toutes les îles, tournés selon l’orientation de leur lit. Les blocs posés ici ne sont pas enregistrés.</gray>");
        Text.chat(p,"  "+button("Appliquer à toutes les îles","/map ile appliquer","green","Remplace les PNJ de chaque île et recalcule les générateurs")
            +" "+button("Revenir sans appliquer","/map ile retour","red","Les changements de l’île modèle sont perdus"));
    }

    /** Copies the template NPCs on every island of the map, then rebuilds generators and goes back. */
    private void applyTemplate(Player p) {
        if(!inTemplate(p))throw new IllegalArgumentException("Ouvre d’abord l’île modèle : /map ile");
        if(map.beds.isEmpty())throw new IllegalArgumentException("La map n’a aucun lit");
        // Membership is computed before any copy is added, so copies never move between islands.
        Map<GameMap.Bed,List<GameMap.Npc>> previous=new LinkedHashMap<>();
        for(GameMap.Bed bed:map.beds)previous.put(bed,islandNpcs(bed));
        int removed=0,added=0;
        for(Map.Entry<GameMap.Bed,List<GameMap.Npc>> entry:previous.entrySet()) {
            GameMap.Bed target=entry.getKey();
            map.npcs.removeAll(entry.getValue());removed+=entry.getValue().size();
            int turns=RushRules.turns(target.facing)-RushRules.turns(templateFacing);
            for(GameMap.Npc npc:templateNpcs) {
                double[] offset=RushRules.rotate(npc.x-0.5,npc.z-0.5,turns);
                GameMap.Npc copy=new GameMap.Npc();
                copy.x=target.x+0.5+offset[0];copy.y=target.y+(npc.y-TEMPLATE_Y);copy.z=target.z+0.5+offset[1];
                copy.yaw=RushRules.turnYaw(npc.yaw,turns);copy.shop=npc.shop;copy.side=-1;
                map.npcs.add(copy);added++;
            }
        }
        selected=null;
        leaveTemplate(p);
        changed();
        Text.ok(p,"<green>Île modèle appliquée : "+templateNpcs.size()+" PNJ sur "+previous.size()+" île(s)</green> <gray>("+added+" placés, "+removed+" remplacés). Pense à</gray> <green>Enregistrer</green><gray>.");
        try{enderChestGenerators(p);}catch(IllegalArgumentException e){Text.error(p,e.getMessage());}
    }
    private void leaveTemplate(Player p) {
        Location back=returns.remove(p.getUniqueId());
        p.teleport(back!=null&&back.getWorld().equals(plugin.world)?back:map.spawns[0]!=null?map.spawn(plugin.world,0):new Location(plugin.world,0.5,66,0.5));
        p.setAllowFlight(true);p.setFlying(true);
    }

    /** One generator above every ender chest inside the border; replaces all generators. */
    private void enderChestGenerators(Player p) {
        double half=map.borderSize/2;
        int minX=(int)Math.floor((map.borderX-half)/16),maxX=(int)Math.floor((map.borderX+half)/16);
        int minZ=(int)Math.floor((map.borderZ-half)/16),maxZ=(int)Math.floor((map.borderZ+half)/16);
        if((long)(maxX-minX+1)*(maxZ-minZ+1)>4096)throw new IllegalArgumentException("Bordure trop grande pour chercher les ender chests (1000 blocs maximum)");
        List<GameMap.Gen> found=new ArrayList<>();
        for(int cx=minX;cx<=maxX;cx++)for(int cz=minZ;cz<=maxZ;cz++) {
            if(!plugin.world.isChunkLoaded(cx,cz)&&!plugin.world.loadChunk(cx,cz,false))continue; // Never generated: nothing built there.
            for(BlockState state:plugin.world.getChunkAt(cx,cz).getTileEntities()) {
                if(state.getType()!=Material.ENDER_CHEST)continue;
                GameMap.Gen gen=new GameMap.Gen();
                gen.x=state.getX()+0.5;gen.y=state.getY()+1.2;gen.z=state.getZ()+0.5;
                found.add(gen);
            }
        }
        if(found.isEmpty())throw new IllegalArgumentException("Aucun ender chest trouvé dans la bordure : générateurs inchangés");
        int before=map.generators.size();
        map.generators.clear();map.generators.addAll(found);changed();
        long spawns=found.stream().filter(g->map.spawnTeam(g)>=0).count();
        Text.ok(p,"<green>"+found.size()+" générateur(s) placé(s) sur les ender chests</green> <gray>(dont "+spawns+" sur les îles de spawn ; "+before+" ancien(s) remplacé(s)).");
    }

    @SuppressWarnings("deprecation")
    void command(Player p,String[] args) {
        try {
            if(args.length==0){menu(p);return;}
            Location at=p.getLocation();
            if(inTemplate(p)&&!Arrays.asList("ile","pnj","info").contains(args[0]))
                throw new IllegalArgumentException("Sur l’île modèle : PNJ uniquement. Applique ou reviens sur la map : /map ile appliquer|retour");
            switch(args[0]) {
                case "spawn": {int s=side(args[1]);map.spawns[s]=new double[]{at.getX(),at.getY(),at.getZ(),at.getYaw(),0};changed();Text.ok(p,"Spawn "+Text.side(s)+" <green>placé ici.");break;}
                case "tp": {int s=side(args[1]);if(map.spawns[s]==null)throw new IllegalArgumentException("Spawn non défini");p.teleport(map.spawn(plugin.world,s));break;}
                case "lit": {
                    String role=teamAlias(args[1]);
                    if(role.equals("flanc")||role.equals("arriere"))role="ile"; // Older commands: every non-spawn island is the same.
                    if(!Arrays.asList("orange","rose","ile").contains(role))throw new IllegalArgumentException("Rôle : ile, orange ou rose");
                    Block b=args.length==5?plugin.world.getBlockAt(Integer.parseInt(args[2]),Integer.parseInt(args[3]),Integer.parseInt(args[4])):p.getTargetBlock((Set<Material>)null,6);
                    Block foot=bedFoot(b);
                    if(foot==null)throw new IllegalArgumentException("Regarde un lit (6 blocs maximum)");
                    GameMap.Bed old=map.bedOf(foot);
                    if(old==null&&map.beds.size()>=16)throw new IllegalArgumentException("16 lits maximum");
                    if(old!=null)map.beds.remove(old);
                    GameMap.Bed node=new GameMap.Bed();
                    node.type=role.equals("ile")?"island":"main";node.owner=node.main()?side(role):-1;
                    node.x=foot.getX();node.y=foot.getY();node.z=foot.getZ();node.facing=Layout.bedFacing(foot.getData()).name().toLowerCase(Locale.ROOT);
                    node.spawn=new double[]{at.getX(),at.getY(),at.getZ(),at.getYaw(),0};
                    String previousSpawn="";
                    if(node.main()) {
                        // One spawn island per team: the previous one becomes a normal island.
                        for(GameMap.Bed other:map.beds)if(other.main()&&other.owner==node.owner){other.type="island";other.owner=-1;other.id=freeIslandId();previousSpawn=" <gray>(l’ancien spawn redevient "+GameMap.bedLabel(other)+")";}
                        map.spawns[node.owner]=node.spawn.clone();
                    }
                    node.id=node.main()?"spawn_"+SIDES.get(node.owner):freeIslandId(); // Renumbered clockwise at the next load.
                    map.beds.add(node);changed();
                    Text.ok(p,"<green>Lit</green> "+GameMap.bedLabel(node)+" <green>défini"+(node.main()?", départ et réapparition ici":"")+".</green>"+previousSpawn);
                    break;
                }
                case "ile": {
                    String action=args.length>1?args[1]:"ouvrir";
                    switch(action) {
                        case "ouvrir": case "modele": enterTemplate(p);break;
                        case "appliquer": applyTemplate(p);break;
                        case "retour":
                            if(!inTemplate(p))throw new IllegalArgumentException("Tu n’es pas sur l’île modèle");
                            selected=null;leaveTemplate(p);refresh();Text.ok(p,"<gray>Retour sur la map, île modèle non appliquée.");
                            break;
                        default: throw new IllegalArgumentException("/map ile [appliquer|retour]");
                    }
                    break;
                }
                case "pnj": npcCommand(p,args,at);break;
                case "gen": {
                    String action=args.length>1?args[1]:"ici";
                    if(action.equals("supprimer")) {
                        GameMap.Gen near=map.generators.stream().min(Comparator.comparingDouble(g->at.distanceSquared(new Location(plugin.world,g.x,g.y,g.z)))).orElse(null);
                        if(near==null||at.distanceSquared(new Location(plugin.world,near.x,near.y,near.z))>9)throw new IllegalArgumentException("Aucun générateur à moins de 3 blocs");
                        map.generators.remove(near);changed();Text.ok(p,"<green>Générateur supprimé.");
                    } else if(action.equals("enderchests")) {
                        enderChestGenerators(p);
                    } else if(action.equals("ici")) {
                        GameMap.Gen gen=new GameMap.Gen();gen.x=at.getBlockX()+0.5;gen.y=at.getBlockY()+0.5;gen.z=at.getBlockZ()+0.5;
                        map.generators.add(gen);changed();Text.ok(p,"<green>Générateur ajouté"+(map.spawnTeam(gen)>=0?" sur une île de spawn (diamant + bonus lits)":"")+".");
                    } else throw new IllegalArgumentException("/map gen [ici|enderchests|supprimer]");
                    break;
                }
                case "bordure": {
                    if(args[1].equals("centre")){map.borderX=at.getBlockX()+0.5;map.borderZ=at.getBlockZ()+0.5;}
                    else map.borderSize=Math.max(16,Math.min(4000,Integer.parseInt(args[1])));
                    border();changed();Text.ok(p,"<green>Bordure : "+(int)map.borderSize+" blocs.");
                    break;
                }
                case "hauteur": {
                    int min=Integer.parseInt(args[1]),max=Integer.parseInt(args[2]);
                    if(min>=max||min<0||max>255)throw new IllegalArgumentException("Hauteurs invalides (min < max, entre 0 et 255)");
                    map.minY=min;map.maxY=max;map.bridgeY=null;changed();Text.ok(p,"<green>Construction entre "+min+" et "+max+".");
                    break;
                }
                case "pont": {
                    int y=args.length>1?Integer.parseInt(args[1]):at.getBlockY()-1;
                    if(y<0||y+GameMap.BUILD_ABOVE_BRIDGE>255||y+GameMap.BUILD_ABOVE_BRIDGE<=map.minY)throw new IllegalArgumentException("Hauteur de pont invalide");
                    map.bridgeY=y;map.maxY=y+GameMap.BUILD_ABOVE_BRIDGE;changed();Text.ok(p,"<green>Pont à Y="+y+", limite à Y="+map.maxY+".");
                    break;
                }
                case "vide": {map.voidY=Integer.parseInt(args[1]);changed();Text.ok(p,"<green>Mort dans le vide sous y = "+map.voidY+".");break;}
                case "info": {Text.send(p,"<gold>"+map.name+"</gold> "+(dirty?"<yellow>(non enregistrée)":"<green>(enregistrée)"));
                    for(String issue:problems())Text.chat(p,"  <red>⚠ "+issue);break;}
                case "save": case "sauver": case "enregistrer": save(p,args.length>1&&args[1].equals("quitter"));break;
                case "quitter": case "quit": {
                    if(dirty&&!(args.length>1&&args[1].equals("force"))){
                        Text.send(p,"<yellow>Modifications non enregistrées.</yellow> "+button("Enregistrer et quitter","/map save quitter","green","Enregistrer puis retourner au lobby")+" "
                            +button("Quitter sans enregistrer","/map quitter force","red","Les modifications seront perdues"));
                    } else close(p);
                    break;
                }
                default: throw new IllegalArgumentException("/map [spawn|tp <orange|rose>] [lit <ile|orange|rose>] [ile [appliquer|retour]] [pnj <boutique|tout>|deplacer|supprimer] [gen [ici|enderchests|supprimer]] [pont [y]|bordure|hauteur|vide|info|save|quitter]");
            }
        } catch(ArrayIndexOutOfBoundsException|NumberFormatException e) {
            Text.error(p,"Paramètres manquants ou invalides : /map pour le menu");
        } catch(IllegalArgumentException e) {
            Text.error(p,e.getMessage());
        }
    }
    /** NPC commands act on the template NPCs on the template island, on the map NPCs elsewhere. */
    private void npcCommand(Player p,String[] args,Location at) {
        boolean inTemplate=inTemplate(p);
        List<GameMap.Npc> npcs=inTemplate?templateNpcs:map.npcs;
        Runnable done=inTemplate?this::refresh:this::changed; // Template edits reach the map only on "Appliquer".
        if(selected!=null&&!npcs.contains(selected))selected=null; // Selected in the other world.
        switch(args[1]) {
            case "deplacer":
                if(selected==null)throw new IllegalArgumentException("Clic droit sur un PNJ pour le sélectionner");
                selected.x=at.getX();selected.y=at.getY();selected.z=at.getZ();selected.yaw=at.getYaw();done.run();Text.ok(p,"<green>PNJ déplacé.");
                break;
            case "supprimer":
                if(selected==null)throw new IllegalArgumentException("Clic droit sur un PNJ pour le sélectionner");
                npcs.remove(selected);selected=null;done.run();Text.ok(p,"<green>PNJ supprimé.");
                break;
            case "boutique":
                if(selected==null)throw new IllegalArgumentException("Clic droit sur un PNJ pour le sélectionner");
                if(!GameMap.NPC_SHOPS.contains(args[2]))throw new IllegalArgumentException("Boutique : blocs, armes, armures, equipement, tout");
                selected.shop=args[2];done.run();Text.ok(p,"<green>Boutique : "+GameMap.shopLabel(args[2])+".");
                break;
            case "hauteur": {
                // Lets a shop stand half sunk in a block, which "Déplacer ici" (player position) cannot do.
                if(selected==null)throw new IllegalArgumentException("Clic droit sur un PNJ pour le sélectionner");
                String how=args.length>2?args[2]:"";
                double delta=how.equals("monter")?0.5:how.equals("descendre")?-0.5:Double.parseDouble(how);
                if(Math.abs(delta)>16)throw new IllegalArgumentException("Décalage de 16 blocs maximum");
                selected.y+=delta;done.run();
                Text.ok(p,"<green>PNJ à y = "+String.format(Locale.ROOT,"%.2f",selected.y)+"</green> <gray>(pieds à "+String.format(Locale.ROOT,"%.2f",selected.y-Math.floor(selected.y))+" dans le bloc "+(int)Math.floor(selected.y)+").</gray> "
                    +button("▲ ½","/map pnj hauteur monter","aqua","Monter d’un demi-bloc")+" "+button("▼ ½","/map pnj hauteur descendre","aqua","Descendre d’un demi-bloc"));
                break;
            }
            default: {
                if(!GameMap.NPC_SHOPS.contains(args[1]))throw new IllegalArgumentException("Boutique : blocs, armes, armures, equipement, tout");
                GameMap.Npc npc=new GameMap.Npc();npc.x=at.getX();npc.y=at.getY();npc.z=at.getZ();npc.yaw=at.getYaw();npc.shop=args[1];npc.side=-1; // Shops serve both teams.
                npcs.add(npc);selected=npc;done.run();
                if(inTemplate){Text.ok(p,"<green>PNJ "+GameMap.shopLabel(npc.shop)+" ajouté à l’île modèle.");return;}
                GameMap.Bed island=map.islandOf(at.getX(),at.getZ());
                Text.ok(p,"<green>PNJ "+GameMap.shopLabel(npc.shop)+" ajouté"+(island!=null?" sur l’île "+island.id:" hors île")+".");
            }
        }
    }

    // ------------------------------------------------------------------ save / close
    /**
     * Saving stops this server gracefully: the orchestrator copies the world once Paper has closed
     * every file (copying live region files is unsafe), then reopens the editor where the admin stood.
     */
    void save(Player p,boolean quit) {
        if(saving){Text.error(p,"Enregistrement déjà en cours");return;}
        saving=true;
        Location at=p.getLocation();
        JsonObject body=new JsonObject();body.addProperty("instance",plugin.config.get("id").getAsString());body.add("map",map.toJson());
        body.addProperty("quit",quit);
        JsonArray position=new JsonArray();for(double v:new double[]{at.getX(),at.getY(),at.getZ(),at.getYaw(),at.getPitch()})position.add(new JsonPrimitive(v));body.add("position",position);
        plugin.api.post("/map/save",body,r->{
            Text.ok(p,"<green><bold>Enregistrement…</bold></green> <gray>"+(quit?"retour au lobby.":"l’éditeur redémarre sur la map enregistrée (quelques secondes).")+"</gray>");
            Text.title(p,"<green><bold>Enregistrement","<gray>"+(quit?"Retour au lobby":"Réouverture de l’éditeur…"),5,60,10);
            plugin.event("map_saving",RushPlugin.fields("map",map.name,"quit",quit),false);
        },error->{saving=false;Text.error(p,"Enregistrement refusé : "+error);});
    }
    private void close(Player p) {
        Text.send(p,"<gray>Fermeture de l’éditeur, retour au lobby…</gray>");
        JsonObject body=new JsonObject();body.addProperty("instance",plugin.config.get("id").getAsString());
        plugin.api.post("/map/close",body,r->{},error->Text.error(p,error));
    }
}
