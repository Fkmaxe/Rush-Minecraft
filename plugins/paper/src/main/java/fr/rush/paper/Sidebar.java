package fr.rush.paper;

import org.bukkit.ChatColor;
import org.bukkit.scoreboard.*;
import java.util.*;

/**
 * Flicker-free sidebar: only changed lines are replaced. 1.9 limits a score entry to 40 characters
 * and a team prefix to 16: each line is a team whose prefix holds the first 16 characters, the rest
 * goes into the entry, which ends with a unique invisible color code so identical lines (blank
 * separators) can coexist.
 */
final class Sidebar {
    private final Scoreboard board;
    private final Objective objective;
    private final List<String> current=new ArrayList<>();
    private String title;
    private int lastSize=-1;

    Sidebar(Scoreboard board,String title) {
        this.board=board;
        objective=board.registerNewObjective("rush_side","dummy");
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        title(title);
    }
    void title(String title) {
        this.title=title;
        objective.setDisplayName(Text.fit(Text.legacy(title),32));
    }

    /** Lines are MiniMessage strings authored by the plugin. */
    void update(List<String> lines) {
        int size=Math.min(15,lines.size());
        for(int i=0;i<size;i++) {
            String legacy=Text.legacy(lines.get(i)),prefix=legacy,rest="";
            if(legacy.length()>16) {
                prefix=Text.fit(legacy,16);
                rest=ChatColor.getLastColors(prefix)+legacy.substring(prefix.length());
            }
            String entry=Text.fit(rest,38)+"§"+Integer.toHexString(i);
            Team team=board.getTeam("rush_l"+i);
            if(team==null)team=board.registerNewTeam("rush_l"+i);
            if(!prefix.equals(team.getPrefix()))team.setPrefix(prefix);
            if(i<current.size()&&current.get(i).equals(entry))continue;
            if(i<current.size()){board.resetScores(current.get(i));team.removeEntry(current.get(i));}
            team.addEntry(entry);
            objective.getScore(entry).setScore(size-i);
            if(i<current.size())current.set(i,entry);else current.add(entry);
        }
        while(current.size()>size) {
            int i=current.size()-1;
            String entry=current.remove(i);
            board.resetScores(entry);
            Team team=board.getTeam("rush_l"+i);
            if(team!=null)team.unregister();
        }
        // Scores encode the order: refresh them only when the line count changed.
        if(size!=lastSize)for(int i=0;i<current.size();i++)objective.getScore(current.get(i)).setScore(size-i);
        lastSize=size;
    }
    String title() { return title; }
}
