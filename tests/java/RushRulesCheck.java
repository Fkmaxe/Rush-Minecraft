package fr.rush.paper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RushRulesCheck {
    public static void main(String[] args) {
        double health=20;
        for(double expected:new double[]{24,28,28,28}) {
            health=RushRules.healthAfterBed(health,4,8);
            if(health!=expected)throw new AssertionError("Heart cap: "+health);
        }
        List<Integer> spawns=new ArrayList<>();
        for(int tick=5;tick<=800*20;tick+=5)
            if(RushRules.generatorDue(tick,180*20,300*20))spawns.add(tick/20);
        if(!spawns.equals(List.of(180,480,780)))throw new AssertionError("Diamond schedule: "+spawns);
        spawns.clear();
        for(int tick=5;tick<=60;tick+=5)
            if(RushRules.generatorDue(tick,6,6))spawns.add(tick);
        if(spawns.size()!=10)throw new AssertionError("Sub-second map periods: "+spawns);
        for(int destinations:new int[]{1,2,3,10}) {
            int total=0;
            for(int i=0;i<destinations;i++)total+=RushRules.rewardShare(8,destinations,i);
            if(total!=8)throw new AssertionError("Reward multiplied or lost: "+total);
        }
        if(RushRules.rewardShare(8,2,0)!=4||RushRules.rewardShare(8,2,1)!=4)
            throw new AssertionError("Each of the two bases must receive 4 TNT");
        Locale.setDefault(Locale.FRANCE);
        if(!RushRules.fuseLabel(29).equals("1.45s")||!RushRules.fuseLabel(-1).equals("0.00s"))
            throw new AssertionError("TNT timer format");
    }
}
