package fr.rush.paper;
public class TntPhysicsCheck {
    static void close(double a,double b,double tolerance){if(Math.abs(a-b)>tolerance)throw new AssertionError(a+" != "+b);}
    static void close(double a,double b){close(a,b,1e-9);}
    /** A standing player's hitbox (0.6 x 1.8 x 0.6), feet one block from the TNT. */
    static double seen(TntPhysics.Sight sight){return TntPhysics.seenPercent(0.7,0,-0.3,1.3,1.8,0.3,sight);}
    public static void main(String[] args){
        // Vanilla samples a player's hitbox on 3 x 5 x 3 points, the grid shifted by 1/22 block.
        int[] rays={0};
        close(seen((x,y,z)->{rays[0]++;return true;}),1);
        if(rays[0]!=45)throw new AssertionError(rays[0]+" rays");
        close(seen((x,y,z)->Math.abs(x-(0.7+1/22.0))>1e-9),30/45.0);
        close(seen((x,y,z)->y>1),18/45.0);  // Only the 2 upper rows of 5 see over a wall.
        close(seen((x,y,z)->false),0);

        close(TntPhysics.impact(1,1),0.875);close(TntPhysics.impact(4,0.5),0.25);close(TntPhysics.impact(8.01,1),0);
        // 1.8 damage: 53 at one block unarmored, 44.52 with the kit's 4 armor points, never under 1 before armor.
        close(TntPhysics.legacyDamage(0.875,0),53);close(TntPhysics.legacyDamage(0.875,4),44.52);
        close(TntPhysics.legacyDamage(0,4),0.84);close(TntPhysics.legacyDamage(1,30),13);

        // Back to the TNT at one block, looking away with the kit: 3.44 forward and 1.74 up (jump plus push).
        double center=0.98/16,impact=TntPhysics.impact(Math.hypot(1,center),1);
        TntPhysics.Velocity push=TntPhysics.push(1,1.62-center,0,impact,0);
        TntPhysics.Velocity jump=TntPhysics.jump(1,0,TntPhysics.legacyDamage(impact,4),15,1).plus(push).clamped();
        close(jump.x(),3.4403,1e-3);close(jump.y(),1.7363,1e-3);close(jump.z(),0);
        // At 2.5 blocks the player is out of the zone: only the push, added to his own motion (standing here).
        TntPhysics.Velocity far=TntPhysics.push(2.5,1.62-center,0,TntPhysics.impact(Math.hypot(2.5,center),1),0);
        TntPhysics.Velocity pushed=TntPhysics.momentum(0,0,0,true).plus(far);
        close(pushed.x(),0.5833,1e-3);close(pushed.y(),0.3637-0.0784,1e-3);
        // Blast protection at its maximum cancels the push; a point-blank push has no direction.
        close(TntPhysics.push(1,1,0,0.8,1).x(),0);close(TntPhysics.push(0,0,0,1,0).y(),0);
        // Looking straight down: straight up, no distance.
        TntPhysics.Velocity down=TntPhysics.jump(0,0,44.52,15,1);
        close(down.x(),0);close(down.y(),1);close(down.z(),0);
        TntPhysics.Velocity capped=new TntPhysics.Velocity(5,-5,1).clamped();
        close(capped.x(),3.9);close(capped.y(),-3.9);close(capped.z(),1);

        // Motion kept after one tick: air friction 0.91, ground 0.546, gravity then drag.
        TntPhysics.Velocity air=TntPhysics.momentum(1,0.5,0,false),ground=TntPhysics.momentum(0.3,0,0,true);
        close(air.x(),0.91);close(air.y(),0.4116);close(ground.x(),0.1638);close(ground.y(),-0.0784);
        TntPhysics.Velocity glide=TntPhysics.glide(new TntPhysics.Velocity(1,0,0),2);
        close(glide.x(),0.8281);close(glide.y(),-0.155232);close(TntPhysics.glide(jump,0).x(),jump.x());
        System.out.println("PASS exposure grid, 1.8 damage, jump in the look direction, additive push, client clamp");
    }
}
