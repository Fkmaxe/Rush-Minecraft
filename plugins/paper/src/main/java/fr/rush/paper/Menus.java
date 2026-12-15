package fr.rush.paper;

import com.google.gson.*;
import net.minecraft.server.v1_9_R2.GameProfileSerializer;
import net.minecraft.server.v1_9_R2.NBTTagCompound;
import org.bukkit.*;
import org.bukkit.craftbukkit.v1_9_R2.entity.CraftPlayer;
import org.bukkit.craftbukkit.v1_9_R2.inventory.CraftItemStack;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.*;
import java.util.function.Consumer;

/** All inventory interfaces of the network (lobby menus, shop, map administration). */
final class Menus implements Listener {
    private final RushPlugin plugin;

    /** Inventory with click actions; merchant windows use Minecraft’s native interface. 1.9 titles: 32 characters. */
    static final class Gui implements InventoryHolder {
        final Inventory inventory;
        final Map<Integer,Consumer<ClickType>> actions=new HashMap<>();
        Gui(int rows,String title){inventory=Bukkit.createInventory(this,rows*9,Text.fit(Text.legacy(title),32));}
        public Inventory getInventory(){return inventory;}
        Gui set(int slot,ItemStack item,Consumer<ClickType> action){inventory.setItem(slot,item);if(action!=null)actions.put(slot,action);else actions.remove(slot);return this;}
        Gui set(int slot,ItemStack item,Runnable action){return set(slot,item,action==null?null:click->action.run());}
        /** Glass frame on the border; keeps content readable and the layout recognizable. */
        Gui frame(){
            int size=inventory.getSize();
            ItemStack pane=icon(Material.STAINED_GLASS_PANE,7," ");
            for(int i=0;i<size;i++)if(i<9||i>=size-9||i%9==0||i%9==8)if(inventory.getItem(i)==null)inventory.setItem(i,pane);
            return this;
        }
        void open(Player p){p.openInventory(inventory);}
    }

    Menus(RushPlugin plugin){this.plugin=plugin;}

    static ItemStack icon(Material type,String name,String... lore){return icon(type,0,name,lore);}
    /** Icon of a 1.9 item variant: data is the color of glass, dyes and banners, or the skull kind. */
    static ItemStack icon(Material type,int data,String name,String... lore) {
        ItemStack stack=new ItemStack(type,1,(short)data);ItemMeta meta=stack.getItemMeta();
        meta.setDisplayName(Text.item(name));
        List<String> lines=new ArrayList<>();for(String l:lore)lines.add(Text.item(l));meta.setLore(lines);
        meta.addItemFlags(ItemFlag.values());stack.setItemMeta(meta);return stack;
    }
    /** Enchantment glint, its line hidden. */
    static ItemStack glow(ItemStack stack){ItemMeta meta=stack.getItemMeta();meta.addEnchant(Enchantment.DURABILITY,1,true);meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);stack.setItemMeta(meta);return stack;}
    static ItemStack count(ItemStack stack,int amount){stack.setAmount(Math.max(1,Math.min(64,amount)));return stack;}
    /** Head with the player's skin when they are on this server (no remote profile lookup). */
    static ItemStack head(String name,String title,String... lore) {
        ItemStack stack=icon(Material.SKULL_ITEM,3,title,lore);
        Player online=Bukkit.getPlayerExact(name);
        return online==null?stack:skin(stack,online);
    }
    /** The forwarded profile (textures included) of an online player as the skull owner. */
    static ItemStack skin(ItemStack skull,Player owner) {
        net.minecraft.server.v1_9_R2.ItemStack nms=CraftItemStack.asNMSCopy(skull);
        NBTTagCompound tag=nms.hasTag()?nms.getTag():new NBTTagCompound();
        NBTTagCompound profile=new NBTTagCompound();
        GameProfileSerializer.serialize(profile,((CraftPlayer)owner).getProfile());
        tag.set("SkullOwner",profile);
        nms.setTag(tag);
        return CraftItemStack.asBukkitCopy(nms);
    }
    static ItemStack back(){return icon(Material.ARROW,"<gray>← Retour");}

    /** Runs a command through the API and shows its formatted answer in chat. */
    void command(Player p,String action,String... args) {
        plugin.api.command(p,action,args,r->{
            Text.ok(p,r.get("message").getAsString());
            if(r.has("lines"))for(JsonElement line:r.getAsJsonArray("lines"))Text.chat(p,"  "+line.getAsString());
        });
    }
    private void suggest(Player p,String command,String hint) {
        p.closeInventory();
        Text.send(p,"<click:suggest_command:'"+command+"'><hover:show_text:\"<gray>Préremplir la commande\"><yellow><u>"+hint+"</u></yellow></hover></click> <dark_gray>("+command+"…)</dark_gray>");
        Text.click(p);
    }

    // ------------------------------------------------------------------ main menu
    void main(Player p) {
        JsonObject pr=plugin.hud.profile(p);JsonObject net=plugin.hud.network();
        String queued=pr!=null&&pr.has("queue")&&!pr.get("queue").isJsonNull()?pr.getAsJsonObject("queue").get("mode").getAsString():null;
        Gui g=new Gui(6,"<dark_gray>Rush</dark_gray> <dark_gray>•</dark_gray> <gold><bold>Menu</bold></gold>");
        g.set(4,head(p.getName(),"<gold>"+p.getName(),profileLore(pr)),()->{});
        String[] modes={"1v1","2v2","3v3","4v4","5v5"};Material[] icons={Material.WOOD_SWORD,Material.STONE_SWORD,Material.IRON_SWORD,Material.GOLD_SWORD,Material.DIAMOND_SWORD};int[] sizes={1,2,3,4,5};
        for(int i=0;i<5;i++) {
            String mode=modes[i];
            int waiting=net.has("queue")?net.getAsJsonObject("queue").get(mode).getAsInt():0;
            boolean in=mode.equals(queued);
            ItemStack item=count(icon(icons[i],"<yellow><bold>"+mode+"</bold></yellow> <gray>— Rush MDT classé",
                "<gray>"+sizes[i]+" joueur(s) par équipe","<gray>En file : <yellow>"+waiting+"</yellow>/"+sizes[i]*2,"",
                in?"<red>■ Clic : quitter la file":"<green>▶ Clic : rejoindre la file"),Math.max(1,waiting));
            g.set(20+i,in?glow(item):item,()->{p.closeInventory();if(in)command(p,"leave");else command(p,"queue",mode);});
        }
        g.set(31,icon(Material.TNT,"<red><bold>Entraînement TNT</bold></red> <gray>— sauts TNT","<gray>Seul, ou avec ton équipe si tu en es le chef.",
            "<gray>TNT et blocs illimités, aucun dégât.","<gray>Chaque saut est mesuré. Non classé.","","<green>▶ Clic : lancer"),()->{p.closeInventory();command(p,"training");});
        g.set(38,icon(Material.BANNER,15,"<aqua>Mon équipe","<gray>Joue en groupe (5 max).",pr!=null&&pr.getAsJsonArray("party").size()>0?"<gray>Membres : <white>"+pr.getAsJsonArray("party").size():"<dark_gray>Aucune équipe","","<yellow>▶ Clic : gérer"),()->team(p));
        g.set(39,icon(Material.EMERALD,"<green>Mes amis","<gray>Demandes, présence, invitations.","","<yellow>▶ Clic : ouvrir"),()->friends(p));
        g.set(40,icon(Material.GOLD_INGOT,"<gold>Classements","<gray>Top 10 par Elo.","","<yellow>▶ Clic : ouvrir"),()->rankings(p,"global"));
        g.set(41,icon(Material.EYE_OF_ENDER,"<light_purple>Parties privées","<gray>Entre amis, non classées.","","<yellow>▶ Clic : ouvrir"),()->privateMenu(p));
        g.set(42,icon(Material.BARRIER,"<red>Quitter la file / le salon","<gray>Annule ta recherche en cours."),()->{p.closeInventory();command(p,"leave");});
        if(pr!=null&&"admin".equals(pr.get("role").getAsString()))
            g.set(45,icon(Material.MAP,"<red><bold>Maps</bold></red> <gray>(admin)","<gray>Créer, éditer, activer les maps.","","<yellow>▶ Clic : ouvrir"),()->maps(p));
        if(pr!=null&&Arrays.asList("admin","moderator").contains(pr.get("role").getAsString()))
            g.set(53,icon(Material.SHIELD,"<aqua><bold>Staff</bold></aqua> <gray>(modération)","<gray>Parties, joueurs, signalements.","","<yellow>▶ Clic : ouvrir"),()->plugin.moderation.menu(p));
        g.set(49,icon(Material.WOOD_DOOR,"<gray>Fermer"),()->p.closeInventory());
        g.frame().open(p);
    }
    static String[] profileLore(JsonObject pr) {
        if(pr==null)return new String[]{"<gray>Chargement du profil…"};
        int w=pr.get("wins").getAsInt(),l=pr.get("losses").getAsInt(),k=pr.get("kills").getAsInt(),d=pr.get("deaths").getAsInt();
        String rank=pr.get("rank").isJsonNull()?"non classé":"#"+pr.get("rank").getAsInt();
        return new String[]{"<gray>Rôle : "+Hud.roleName(pr.get("role").getAsString()),
            "<gray>Elo : <gold>"+pr.get("rating").getAsInt()+"</gold> <dark_gray>("+rank+")",
            "<gray>Victoires : <green>"+w+"</green> <dark_gray>|</dark_gray> <gray>Défaites : <red>"+l,
            "<gray>K/D : <yellow>"+String.format(Locale.ROOT,"%.2f",d==0?k:(double)k/d)+"</yellow> <dark_gray>|</dark_gray> <gray>Lits : <aqua>"+pr.get("beds").getAsInt()};
    }

    // ------------------------------------------------------------------ team
    void team(Player p) {
        plugin.api.command(p,"team",new String[]{"list"},r->{
            Gui g=new Gui(6,"<dark_gray>Rush •</dark_gray> <aqua><bold>Équipe</bold></aqua>");
            boolean leader=r.get("leader").getAsBoolean();JsonArray members=r.getAsJsonArray("members");
            g.set(4,icon(Material.BANNER,15,members.size()==0?"<gray>Aucune équipe":r.get("message").getAsString(),
                "<gray>Le chef inscrit toute l’équipe en file.","<gray>Invite jusqu’à 4 joueurs."),()->{});
            int slot=11;
            for(JsonElement e:members) {
                JsonObject m=e.getAsJsonObject();String name=m.get("name").getAsString();boolean self=name.equals(p.getName());
                List<String> lore=new ArrayList<>(Arrays.asList(m.get("owner").getAsBoolean()?"<gold>♛ Chef":"<gray>Membre",m.get("online").getAsBoolean()?"<green>● En ligne":"<red>● Hors ligne"));
                if(leader&&!self){lore.add("");lore.add("<red>Clic droit : retirer");}
                g.set(slot++,head(name,(m.get("owner").getAsBoolean()?"<gold>":"<white>")+name,lore.toArray(new String[0])),
                    click->{if(leader&&!self&&click.isRightClick()){command(p,"team","kick",name);reopen(p,()->team(p));}});
            }
            slot=29;
            for(JsonElement e:r.getAsJsonArray("invites")) {
                if(slot>33)break;String name=e.getAsString();
                g.set(slot++,glow(head(name,"<yellow>Invitation de "+name,"<gray>Rejoindre son équipe ?","","<green>Clic gauche : accepter","<red>Clic droit : refuser")),
                    click->{command(p,"team",click.isRightClick()?"deny":"accept",name);reopen(p,()->team(p));});
            }
            if(leader||members.size()==0)g.set(48,icon(Material.EMERALD,"<green>Inviter un joueur","<gray>Parmi les joueurs connectés."),()->players(p,"team"));
            g.set(49,back(),()->main(p));
            if(members.size()>0)g.set(50,icon(Material.BARRIER,leader?"<red>Dissoudre l’équipe":"<red>Quitter l’équipe"),()->{command(p,"team","leave");reopen(p,()->team(p));});
            g.frame().open(p);
        });
    }
    /** Re-open a menu after the API had time to apply the click. */
    private void reopen(Player p,Runnable menu){Bukkit.getScheduler().runTaskLater(plugin,()->{if(p.isOnline()&&p.getOpenInventory().getTopInventory().getHolder() instanceof Gui)menu.run();},6);}

    // ------------------------------------------------------------------ friends
    void friends(Player p) {
        plugin.api.command(p,"friend",new String[]{"list"},r->{
            Gui g=new Gui(6,"<dark_gray>Rush •</dark_gray> <green><bold>Amis</bold></green>");
            g.set(4,icon(Material.EMERALD,r.get("message").getAsString(),"<gray>Clic gauche sur un ami en ligne :","<gray>l’inviter dans ton équipe."),()->{});
            int[] slots={10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};int i=0;
            JsonArray friends=r.getAsJsonArray("friends");
            for(JsonElement e:friends) {
                if(i>=slots.length)break;
                JsonObject f=e.getAsJsonObject();String name=f.get("name").getAsString();String status=f.get("status").getAsString();
                ItemStack item;
                switch(status){
                    case "online":item=head(name,"<green>"+name,"<green>● En ligne","","<yellow>Clic gauche : inviter dans l’équipe","<red>Clic droit : retirer");break;
                    case "offline":item=icon(Material.SKULL_ITEM,0,"<gray>"+name,"<red>● Hors ligne","","<red>Clic droit : retirer");break;
                    case "incoming":item=glow(head(name,"<aqua>"+name,"<aqua>Demande reçue","","<green>Clic gauche : accepter","<red>Clic droit : refuser"));break;
                    default:item=icon(Material.PAPER,"<gray>"+name,"<dark_gray>Demande envoyée","","<red>Clic droit : annuler");
                }
                g.set(slots[i++],item,click->{
                    if(status.equals("incoming"))command(p,"friend",click.isRightClick()?"deny":"accept",name);
                    else if(click.isRightClick())command(p,"friend","remove",name);
                    else if(status.equals("online"))command(p,"team","invite",name);
                    else return;
                    reopen(p,()->friends(p));
                });
            }
            if(friends.size()>slots.length)g.set(43,icon(Material.BOOK,"<gray>… et "+(friends.size()-slots.length)+" autres","<gray>/friend list pour tout voir"),()->{});
            g.set(48,icon(Material.INK_SACK,10,"<green>Ajouter un ami","<gray>Parmi les joueurs connectés."),()->players(p,"friend"));
            g.set(49,back(),()->main(p));
            g.set(50,icon(Material.NAME_TAG,"<yellow>Ajouter par pseudo","<gray>Joueur absent ou sur un autre serveur."),()->suggest(p,"/friend add ","Clique ici puis saisis le pseudo"));
            g.frame().open(p);
        });
    }

    // ------------------------------------------------------------------ rankings
    void rankings(Player p,String mode) {
        plugin.api.command(p,"leaderboard",new String[]{mode},r->{
            Gui g=new Gui(6,"<dark_gray>Rush •</dark_gray> <gold><bold>Classement "+mode+"</bold></gold>");
            int[] slots={13,21,22,23,29,30,31,32,33,40};int i=0;
            for(JsonElement e:r.getAsJsonArray("rows")) {
                JsonObject row=e.getAsJsonObject();String name=row.get("name").getAsString();
                int w=row.get("wins").getAsInt(),l=row.get("losses").getAsInt();
                String place=i==0?"<gold><bold>#1</bold></gold>":i==1?"<white><bold>#2</bold></white>":i==2?"<gold><bold>#3</bold></gold>":"<gray>#"+(i+1);
                g.set(slots[i++],count(head(name,place+" <white>"+name,"<gray>Elo : <gold>"+row.get("rating").getAsInt(),
                    "<gray>V/D : <green>"+w+"</green>/<red>"+l+"</red> <dark_gray>("+(w+l==0?0:Math.round(100.0*w/(w+l)))+" %)",
                    "<gray>Kills : <yellow>"+row.get("kills").getAsInt()+"</yellow> <dark_gray>|</dark_gray> <gray>Lits : <aqua>"+row.get("beds").getAsInt()),i),()->{});
            }
            if(i==0)g.set(22,icon(Material.GLASS_BOTTLE,"<gray>Aucune partie classée","<gray>Sois le premier !"),()->{});
            String[] tabs={"global","1v1","2v2","3v3","4v4","5v5"};int[] tabSlots={45,46,47,51,52,53};
            for(int t=0;t<6;t++){String tab=tabs[t];ItemStack item=icon(tab.equals("global")?Material.NETHER_STAR:Material.PAPER,(tab.equals(mode)?"<gold><bold>":"<yellow>")+tab,tab.equals(mode)?"<green>● Affiché":"<gray>Clic : afficher");
                g.set(tabSlots[t],tab.equals(mode)?glow(item):item,()->rankings(p,tab));}
            g.set(49,back(),()->main(p));
            g.frame().open(p);
        });
    }

    // ------------------------------------------------------------------ private rooms
    void privateMenu(Player p) {
        plugin.api.query(p,"private",new String[]{"list"},r->room(p,r.getAsJsonObject("room")),missing->{
            Gui g=new Gui(5,"<dark_gray>Rush •</dark_gray> <light_purple><bold>Parties privées</bold></light_purple>");
            String[] modes={"1v1","2v2","3v3","4v4","5v5"};
            for(int i=0;i<5;i++){String mode=modes[i];
                g.set(11+i,icon(Material.EYE_OF_ENDER,"<light_purple>Créer un salon "+mode,"<gray>Non classé, tu choisis les joueurs.","","<yellow>▶ Clic : créer"),()->{command(p,"private","create",mode);reopen(p,()->privateMenu(p));});}
            g.set(31,icon(Material.TRIPWIRE_HOOK,"<aqua>Rejoindre avec un code","<gray>Code donné par le créateur."),()->suggest(p,"/private join ","Clique ici puis saisis le code"));
            g.set(40,back(),()->main(p));
            g.frame().open(p);
        });
    }
    private void room(Player p,JsonObject room) {
        String code=room.get("code").getAsString();int size=room.get("size").getAsInt();JsonArray players=room.getAsJsonArray("players");
        boolean owner=room.get("owner").getAsString().equals(p.getName());boolean full=players.size()==size;
        Gui g=new Gui(6,"<dark_gray>Salon</dark_gray> <light_purple><bold>"+code+"</bold></light_purple> <dark_gray>• "+room.get("mode").getAsString()+"</dark_gray>");
        g.set(4,icon(Material.NAME_TAG,"<light_purple>Salon "+code,"<gray>Mode : <white>"+room.get("mode").getAsString(),"<gray>Joueurs : <white>"+players.size()+"/"+size,
            "<gray>Créateur : <yellow>"+room.get("owner").getAsString(),"","<gray>Ordre d’arrivée : orange, rose, orange…"),()->{});
        for(int i=0;i<size;i++) {
            int slot=(i%2==0?19:23)+(i/2)%3+(i/6)*9; // Orange on the left, pink on the right.
            if(i<players.size()){String name=players.get(i).getAsString();g.set(slot,head(name,(i%2==0?"<gold>":"<light_purple>")+name,i%2==0?"<gold>Équipe orange":"<light_purple>Équipe rose"),()->{});}
            else g.set(slot,icon(Material.STAINED_GLASS,i%2==0?1:6,"<dark_gray>Place libre"),()->{});
        }
        g.set(48,icon(Material.EMERALD,"<green>Inviter un ami","<gray>Envoie un bouton « Rejoindre »."),()->players(p,"private"));
        g.set(49,back(),()->main(p));
        if(owner)g.set(50,full?glow(icon(Material.INK_SACK,10,"<green><bold>Démarrer la partie","<gray>Partie non classée.")):icon(Material.INK_SACK,8,"<gray>En attente de joueurs","<gray>"+players.size()+"/"+size),
            ()->{if(full){p.closeInventory();command(p,"private","start");}});
        g.set(53,icon(Material.BARRIER,owner?"<red>Fermer le salon":"<red>Quitter le salon"),()->{p.closeInventory();command(p,"leave");});
        g.frame().open(p);
    }

    // ------------------------------------------------------------------ player picker
    void players(Player p,String kind) {
        plugin.api.command(p,"players",new String[]{},r->{
            String verb=kind.equals("team")?"Inviter dans l’équipe":kind.equals("friend")?"Demander en ami":"Inviter dans le salon";
            Gui g=new Gui(6,"<yellow><bold>"+verb+"</bold></yellow>");int i=0;
            for(JsonElement value:r.getAsJsonArray("players")) {
                if(i>=45)break;String name=value.getAsString();
                g.set(i++,head(name,"<white>"+name,"","<yellow>▶ Clic : "+verb.toLowerCase(Locale.ROOT)),()->{
                    if(kind.equals("team"))command(p,"team","invite",name);
                    else if(kind.equals("friend"))command(p,"friend","add",name);
                    else command(p,"private","invite",name);
                    p.closeInventory();});
            }
            if(i==0)g.set(22,icon(Material.GLASS_BOTTLE,"<gray>Personne d’autre n’est connecté"),()->{});
            g.set(49,back(),()->{if(kind.equals("team"))team(p);else if(kind.equals("friend"))friends(p);else privateMenu(p);});
            String cmd=kind.equals("team")?"/team invite ":kind.equals("friend")?"/friend add ":"/private invite ";
            g.set(53,icon(Material.NAME_TAG,"<yellow>Par pseudo"),()->suggest(p,cmd,"Clique ici puis saisis le pseudo"));
            g.open(p);
        });
    }

    // ------------------------------------------------------------------ shop
    void shop(Player p) {
        if(plugin.arena==null||!plugin.arena.canShop(p)){Text.error(p,"Boutique disponible près de ta base pendant la partie.");return;}
        Gui g=new Gui(3,"<dark_gray>Rush •</dark_gray> <gold><bold>Boutique</bold></gold>");
        ItemStack[] icons={new ItemStack(Material.SANDSTONE,1,(short)2),new ItemStack(Material.IRON_SWORD),new ItemStack(Material.IRON_CHESTPLATE),new ItemStack(Material.GOLDEN_APPLE)};
        for(int i=0;i<4;i++){String shop=GameMap.SHOPS.get(i);
            long articles=0;for(RushItems.Offer o:plugin.items.offers)if(o.category().equals(shop)&&plugin.items.available(o))articles++;
            ItemStack shopIcon=icon(icons[i].getType(),icons[i].getDurability(),"<yellow><bold>"+GameMap.shopLabel(shop),"<gray>"+articles+" article(s)","","<yellow>▶ Clic : ouvrir");
            if(shop.equals("armes"))shopIcon.addUnsafeEnchantment(Enchantment.DAMAGE_ALL,1);
            g.set(10+i*2,shopIcon,()->category(p,shop,true));}
        g.set(22,wallet(p),()->{});
        g.frame().open(p);
    }
    void category(Player p,String shop,boolean fromHub) {
        if(plugin.arena==null||!plugin.arena.canShop(p))return;
        // Opening a different window must happen outside the hub's InventoryClickEvent.
        Bukkit.getScheduler().runTask(plugin,()->plugin.items.openTrades(p,shop));
    }
    private static ItemStack wallet(Player p) {
        return icon(Material.CHEST,"<gold>Tes ressources","<gray>Bronze : <gold>"+RushItems.amount(p,Material.CLAY_BRICK),"<gray>Fer : <white>"+RushItems.amount(p,Material.IRON_INGOT),"<gray>Or : <yellow>"+RushItems.amount(p,Material.GOLD_INGOT),"<gray>Diamants : <aqua>"+RushItems.amount(p,Material.DIAMOND));
    }
    static String currency(Material m){
        switch(m){case CLAY_BRICK:return "Bronze";case IRON_INGOT:return "Fer";case DIAMOND:return "Diamant";default:return "Or";}
    }

    // ------------------------------------------------------------------ maps (admin)
    void maps(Player p) {
        plugin.api.command(p,"map",new String[]{"list"},r->{
            Gui g=new Gui(6,"<dark_gray>Rush •</dark_gray> <red><bold>Maps</bold></red>");
            int[] slots={10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};int i=0;
            for(JsonElement e:r.getAsJsonArray("maps")) {
                if(i>=slots.length)break;JsonObject m=e.getAsJsonObject();String name=m.get("name").getAsString();boolean on=m.get("enabled").getAsBoolean();
                List<String> lore=new ArrayList<>(Arrays.asList(on?"<green>✔ Active":"<red>✘ Inactive","<gray>Modes : <white>"+String.join(", ",new Gson().fromJson(m.get("modes"),String[].class)),
                    "<gray>PNJ : <white>"+m.get("npcs").getAsInt()+"</white> <dark_gray>|</dark_gray> <gray>Générateurs : <white>"+m.get("generators").getAsInt()));
                for(JsonElement problem:m.getAsJsonArray("problems"))lore.add("<red>⚠ "+problem.getAsString());
                lore.addAll(Arrays.asList("","<yellow>Clic gauche : éditer","<yellow>Clic droit : "+(on?"désactiver":"activer"),"<red>Maj + clic droit : supprimer"));
                ItemStack item=icon(on?Material.MAP:Material.EMPTY_MAP,"<gold><bold>"+name,lore.toArray(new String[0]));
                g.set(slots[i++],on?glow(item):item,click->{
                    if(click==ClickType.SHIFT_RIGHT){p.closeInventory();command(p,"map","delete",name);}
                    else if(click.isRightClick()){command(p,"map",on?"disable":"enable",name);reopen(p,()->maps(p));}
                    else{p.closeInventory();command(p,"map","edit",name);}
                });
            }
            g.set(48,icon(Material.BOOK_AND_QUILL,"<green>Créer une map","<gray>Modèles : classic, vide, ou copie d’une map."),()->suggest(p,"/map create ","Clique ici puis saisis : nom [classic|vide|map]"));
            g.set(49,back(),()->main(p));
            g.frame().open(p);
        });
    }

    @EventHandler public void click(InventoryClickEvent e) {
        if(!(e.getView().getTopInventory().getHolder() instanceof Gui))return;
        Gui g=(Gui)e.getView().getTopInventory().getHolder();
        e.setCancelled(true);
        if(e.getRawSlot()<0||e.getRawSlot()>=g.inventory.getSize())return;
        Consumer<ClickType> action=g.actions.get(e.getRawSlot());
        if(action!=null&&e.getWhoClicked() instanceof Player){Text.click((Player)e.getWhoClicked());action.accept(e.getClick());}
    }
    @EventHandler public void drag(InventoryDragEvent e){if(e.getView().getTopInventory().getHolder() instanceof Gui)e.setCancelled(true);}
}
