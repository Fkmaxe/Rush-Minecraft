package fr.rush.paper;
public class CombatPhysicsCheck {
    static void close(double a,double b){if(Math.abs(a-b)>1e-9)throw new AssertionError(a+" != "+b);}
    static CombatPhysics.Impulse hit(boolean sprint,int enchant,boolean grounded,double y){
        return CombatPhysics.impulse(.30,.28,.08,.02,.08,.48,.32,sprint,enchant,grounded,y);
    }
    public static void main(String[] args){
        close(hit(false,0,true,0).horizontal(),.30);close(hit(false,0,true,0).vertical(),.28);
        close(hit(true,0,true,0).horizontal(),.38);close(hit(true,0,true,0).vertical(),.30);
        close(hit(true,1,true,0).horizontal(),.46);close(hit(true,100,true,0).horizontal(),.48);
        close(hit(true,1,false,.1).vertical(),.1);close(hit(true,1,false,-.3).vertical(),-.3);
        close(hit(false,0,false,2).vertical(),.32);
        double y=.2;for(int i=0;i<20;i++)y=hit(true,1,false,y).vertical();close(y,.2);
        System.out.println("PASS ground/sprint/enchant caps and no repeated air lift");
    }
}
