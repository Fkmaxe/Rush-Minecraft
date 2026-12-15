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
        // Island template: an NPC 3 blocks in front of a south bed (+z) and 2 to its east (+x).
        int q=RushRules.turns("west")-RushRules.turns("south");
        double[] west=RushRules.rotate(2,3,q);
        if(west[0]!=-3||west[1]!=2)throw new AssertionError("South → west island: "+west[0]+","+west[1]);
        double[] north=RushRules.rotate(2,3,RushRules.turns("north")-RushRules.turns("south"));
        if(north[0]!=-2||north[1]!=-3)throw new AssertionError("South → north island");
        double[] back=RushRules.rotate(west[0],west[1],RushRules.turns("south")-RushRules.turns("west"));
        if(back[0]!=2||back[1]!=3)throw new AssertionError("Rotation round trip");
        // The facing direction itself must turn like a yaw: south (0,1) seen from a west bed is (-1,0).
        double[] facing=RushRules.rotate(0,1,1);
        if(facing[0]!=-1||facing[1]!=0)throw new AssertionError("Rotation direction must follow yaw");
        if(RushRules.turnYaw(90,1)!=-180||RushRules.turnYaw(-90,1)!=0||RushRules.turnYaw(-90,3)!=-180||RushRules.turnYaw(0,2)!=-180)
            throw new AssertionError("Yaw turn");
        String jump=RushRules.jumpReport(23.44,11.96,37,2,true);
        if(!jump.contains("23,4 blocs")||!jump.contains("+12,0")||!jump.contains("1,85 s")||!jump.contains("2 TNT")||!jump.contains("Record"))
            throw new AssertionError("Jump report: "+jump);
        String plain=RushRules.jumpReport(8,-1,20,1,false);
        if(plain.contains("TNT")||plain.contains("Record")||!plain.contains("+0,0"))throw new AssertionError("Plain jump report: "+plain);
        // MDT: orange bed (935,992), rose bed (992,935), neighbours across the north-west corner; mid of radius 18.
        double[][] walled={{960.5,960.5},{930,930},{992.5,992.5},{975,965}};
        double[][] free={{943.5,981.5},{981.5,943.5},{1011,1011},{940,1024},{1024,940},{1100,1100},{1100,950},{935.5,992.5}};
        for(double[] p:walled)if(!mdtWall(p))throw new AssertionError("Must be walled: "+p[0]+","+p[1]);
        for(double[] p:free)if(mdtWall(p))throw new AssertionError("Must stay buildable: "+p[0]+","+p[1]);
        // Spawns facing each other across the mid: no wall at all.
        for(double x=-90;x<=90;x+=3)for(double z=-90;z<=90;z+=3)
            if(RushRules.betweenSpawns(x,z,0.5,0.5,-31.5,0.5,32.5,0.5,22,12))throw new AssertionError("Opposite spawns walled");
    }

    private static boolean mdtWall(double[] p) {
        return RushRules.betweenSpawns(p[0],p[1],1024.5,1024.5,935.5,992.5,992.5,935.5,22,12);
    }
}
