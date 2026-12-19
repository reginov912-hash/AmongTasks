package ru.amongtasks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;

import static org.bukkit.Material.*;

/** Coordinates are relative to the lodestone on the laboratory floor. */
final class CrystalLab {
    enum Node {
        DESK(0, 0, "§fПульт", LODESTONE, AMETHYST_CLUSTER),
        GOLD(-5, 4, "§eЗолото", GOLD_BLOCK, YELLOW_STAINED_GLASS),
        DIAMOND(5, 4, "§bАлмаз", DIAMOND_BLOCK, LIGHT_BLUE_STAINED_GLASS),
        EMERALD(8, -1, "§aИзумруд", EMERALD_BLOCK, LIME_STAINED_GLASS),
        AMETHYST(1, -4, "§dАметист", AMETHYST_BLOCK, MAGENTA_STAINED_GLASS);

        final int x, z;
        final String label;
        final Material core, glass;
        Node(int x, int z, String label, Material core, Material glass) {
            this.x=x; this.z=z; this.label=label; this.core=core; this.glass=glass;
        }
    }

    static final class Run {
        final List<Node> order = new ArrayList<>(List.of(Node.values()));
        int step;
        Run() {
            order.remove(Node.DESK);
            Collections.shuffle(order);
        }
        boolean charged() { return step == order.size(); }
        Node next() { return charged() ? Node.DESK : order.get(step); }
        String route() {
            return order.stream().map(n -> n.label).collect(Collectors.joining(" §7→ ")) + " §7→ " + Node.DESK.label;
        }
        String hint() { return step + "/" + order.size() + " §7• §fПКМ " + next().label; }
    }

    private record Offset(int x, int y, int z) {}
    private final Map<Offset,Material> plan = new LinkedHashMap<>();
    private final Map<Offset,Node> controls = new LinkedHashMap<>();
    private final int x,y,z;

    CrystalLab(int x,int y,int z) {
        this.x=x; this.y=y; this.z=z;
        // Low cross-shaped console, under a suspended light frame.
        for (int i=-1; i<=1; i++) for (int j=-1; j<=1; j++) {
            if (i==0 && j==0) continue;
            boolean edge = i*j==0;
            put(i,0,j,edge ? SMOOTH_QUARTZ : POLISHED_DEEPSLATE_SLAB,Node.DESK);
            if (edge) put(i,1,j,CYAN_CARPET,Node.DESK);
        }
        put(0,0,0,LODESTONE,Node.DESK);
        put(0,1,0,AMETHYST_CLUSTER,Node.DESK);
        for (int i=-2; i<=2; i++) for (int j=-2; j<=2; j++) {
            if (Math.max(Math.abs(i),Math.abs(j))!=2) continue;
            boolean corner = Math.abs(i*j)==4;
            put(i,4,j,corner ? SEA_LANTERN : i*j==0 ? POLISHED_DEEPSLATE_SLAB : CYAN_STAINED_GLASS,null);
            if (corner) put(i,5,j,END_ROD,null);
        }
        for (Node n:Node.values()) {
            if (n==Node.DESK) continue;
            // The east column is rotated to face the middle of the room.
            int dx=n==Node.EMERALD ? 0 : 1, dz=1-dx;
            put(n.x,0,n.z,SEA_LANTERN,n);
            put(n.x,1,n.z,n.core,n);
            put(n.x,2,n.z,n.glass,n);
            put(n.x,3,n.z,SEA_LANTERN,n);
            put(n.x,4,n.z,POLISHED_DEEPSLATE_SLAB,n);
            for (int sign : new int[]{-1,1}) {
                int a=n.x+sign*dx, b=n.z+sign*dz;
                put(a,0,b,POLISHED_DEEPSLATE,n);
                put(a,1,b,n.glass,n);
                put(a,2,b,END_ROD,n);
                put(a,3,b,SMOOTH_QUARTZ_SLAB,n);
            }
        }
    }

    private void put(int dx,int dy,int dz,Material material,Node node) {
        Offset key=new Offset(dx,dy,dz);
        if (plan.put(key,material)!=null) throw new IllegalStateException("Lab overlap " + key);
        if (node!=null) controls.put(key,node);
    }
    private Block at(World w,Offset pos) {
        return w.getBlockAt(x+pos.x,y+pos.y,z+pos.z);
    }
    Node clicked(Block block) {
        Offset pos=new Offset(block.getX()-x,block.getY()-y,block.getZ()-z);
        return plan.get(pos)==block.getType() ? controls.get(pos) : null;
    }
    Location target(World w,Node node) {
        return new Location(w,x+node.x+.5,y+(node==Node.DESK ? 1.8 : 2.45),z+node.z+.5);
    }
    void pulse(Player p,Node node) {
        Location center=target(p.getWorld(),node);
        for (int i=0;i<20;i++) {
            double a=2*Math.PI*i/20;
            p.spawnParticle(Particle.END_ROD,center.clone().add(1.05*Math.cos(a),.12*Math.sin(2*a),1.05*Math.sin(a)),1,0,0,0,.015);
        }
    }

    boolean functional(World w) {
        for (Node n:Node.values())
            if (w.getBlockAt(x+n.x,y+(n==Node.DESK ? 0 : 1),z+n.z).getType()!=n.core) return false;
        return true;
    }

    // Only the matching iron room may be furnished. Check the entire plan before
    // changing anything, including after a partially completed server shutdown.
    int furnish(World w) {
        if (y<=w.getMinHeight() || y+6>=w.getMaxHeight()
            || w.getBlockAt(x+8,y+3,z-4).getType()!=BEACON
            || w.getBlockAt(x+10,y+1,z+2).getType()!=GLASS_PANE
            || w.getBlockAt(x+8,y+1,z-5).getType()!=BREWING_STAND
            || w.getBlockAt(x,y+6,z).getType()!=IRON_BLOCK) return -1;
        for (var entry:plan.entrySet()) {
            Block b=at(w,entry.getKey());
            if (!b.isEmpty() && b.getType()!=entry.getValue()) return -1;
            if (entry.getKey().y==0 && !b.getRelative(BlockFace.DOWN).getType().isSolid()) return -1;
        }
        int count=0;
        for (var entry:plan.entrySet()) {
            Block b=at(w,entry.getKey());
            if (!b.isEmpty()) continue;
            var data=entry.getValue().createBlockData();
            if (data instanceof Directional direction) direction.setFacing(BlockFace.UP);
            b.setBlockData(data,false);
            count++;
        }
        return count;
    }
}
