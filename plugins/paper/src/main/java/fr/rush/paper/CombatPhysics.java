package fr.rush.paper;

/** One impulse per accepted hit. No horizontal accumulation and no repeated air lift. */
final class CombatPhysics {
    record Impulse(double horizontal,double vertical) {}
    static Impulse impulse(double base,double vertical,double sprintExtra,double sprintVertical,double enchantExtra,
                           double maxHorizontal,double maxVertical,boolean sprint,int enchantLevel,boolean grounded,double currentY) {
        double horizontal=Math.min(maxHorizontal,base+(sprint?sprintExtra:0)+Math.max(0,enchantLevel)*enchantExtra);
        double y=grounded?Math.min(maxVertical,vertical+(sprint?sprintVertical:0)):Math.min(maxVertical,currentY);
        return new Impulse(Math.max(0,horizontal),y);
    }
}
