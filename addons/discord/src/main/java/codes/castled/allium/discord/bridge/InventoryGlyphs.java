package codes.castled.allium.discord.bridge;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;

/** Original miniature illustrations for common equipment when no resource pack is installed. */
final class InventoryGlyphs {
    private static final int OUTLINE = 0x101320;
    private static final int HANDLE = 0xb97a48;
    private final Graphics2D g;
    private final boolean ghost;

    private InventoryGlyphs(Graphics2D graphics, boolean ghost) {
        this.g = graphics;
        this.ghost = ghost;
        g.setStroke(new BasicStroke(1.25f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    }

    static boolean draw(Graphics2D graphics, String id, int x, int y, int size, boolean ghost) {
        if (!id.startsWith("minecraft:")) return false;
        Graphics2D local = (Graphics2D) graphics.create();
        try {
            local.translate(x, y);
            local.scale(size / 32.0, size / 32.0);
            return new InventoryGlyphs(local, ghost).draw(id.substring(10));
        } finally {
            local.dispose();
        }
    }

    private boolean draw(String id) {
        String form = id.substring(id.lastIndexOf('_') + 1);
        int metal = material(id);
        int light = tint(metal, 0.46f), shadow = tint(metal, -0.32f);
        switch (form) {
            case "sword": case "pickaxe": case "axe": case "hoe": case "shovel":
                g.rotate(Math.PI / 4, 16, 16);
                shape(HANDLE, 14,6, 18,6, 18,31, 14,31);
                facet(0xf2b879, 15,7, 16,7, 16,30, 15,30);
                if (form.equals("sword")) {
                    shape(metal, 16,-2, 20,3, 19,20, 13,20, 12,3);
                    facet(light, 16,-1, 16,19, 14,19, 13,4);
                    shape(0xe1a74f, 8,18, 24,18, 24,22, 21,22, 20,21, 12,21, 11,22, 8,22);
                    shape(0xe1a74f, 13,29, 19,29, 19,33, 13,33);
                } else if (form.equals("pickaxe") || form.equals("hoe")) {
                    int end = form.equals("hoe") ? 20 : 27;
                    shape(metal, 3,13, 5,6, 10,3, 21,3, end,7, end,12, 20,8, 11,8);
                    facet(light, 6,7, 10,4, 20,4, end-1,8, 19,6, 11,6);
                } else if (form.equals("shovel")) {
                    shape(metal, 16,0, 23,4, 22,11, 16,15, 10,11, 9,4);
                    facet(light, 16,1, 15,11, 11,9, 10,5);
                } else {
                    shape(metal, 6,0, 19,3, 23,5, 22,10, 14,10, 10,15, 4,13, 2,7);
                    facet(light, 6,1, 5,7, 8,14, 5,12, 3,7);
                }
                break;
            case "helmet":
                shape(metal, 3,23, 3,12, 9,6, 23,6, 29,12, 29,23, 23,26, 23,16, 9,16, 9,26);
                facet(light, 4,14, 4,12, 9,7, 21,7, 13,10, 10,14);
                facet(shadow, 21,9, 28,13, 28,22, 24,24, 24,15);
                break;
            case "chestplate":
                shape(metal, 2,8, 10,3, 13,9, 19,9, 22,3, 30,8, 30,16, 25,15, 25,28, 7,28, 7,15, 2,16);
                facet(light, 3,9, 10,4, 11,8, 7,12, 3,12);
                facet(light, 9,14, 15,16, 15,22, 9,20);
                facet(shadow, 8,23, 16,26, 24,21, 24,27, 8,27);
                facet(shadow, 23,5, 29,9, 29,14, 26,13);
                break;
            case "leggings":
                shape(metal, 6,3, 26,3, 27,29, 19,29, 18,14, 14,14, 13,29, 5,29);
                facet(light, 7,4, 23,4, 22,7, 10,7, 8,25, 6,25);
                facet(shadow, 21,11, 25,9, 26,28, 20,28, 20,24, 23,24);
                line(OUTLINE, 7,9, 25,9);
                break;
            case "boots":
                for (int x : new int[]{0, 15}) {
                    shape(metal, x+6,7, x+14,7, x+14,26, x+1,26, x+1,20, x+6,17);
                    facet(light, x+7,8, x+13,8, x+13,11, x+7,11);
                    facet(shadow, x+2,22, x+13,22, x+13,25, x+2,25);
                }
                break;
            case "shield":
                shape(0xbec8d3, 4,6, 16,2, 28,6, 26,21, 16,30, 6,21);
                shape(HANDLE, 7,8, 16,5, 25,8, 23,20, 16,26, 9,20);
                facet(0x825134, 16,6, 24,9, 22,19, 16,25);
                break;
            case "elytra":
                for (int i = 0; i < 2; i++) {
                    shape(0x94a3c1, 15,3, 9,6, 4,15, 1,29, 11,25, 15,16);
                    facet(0xd4def7, 13,5, 7,14, 3,26, 5,16, 10,7);
                    g.translate(32,0);
                    g.scale(-1,1);
                }
                break;
            case "diamond": case "emerald":
                shape(metal, 2,13, 9,5, 23,5, 30,13, 16,28);
                facet(shadow, 17,27, 22,13, 29,13);
                facet(light, 3,13, 9,6, 14,6, 10,13);
                facet(0xdafef7, 11,13, 17,6, 21,13);
                facet(light, 10,14, 21,14, 16,25);
                break;
            case "ingot":
                shape(metal, 2,18, 5,11, 21,6, 28,11, 30,18, 13,26, 2,22);
                facet(light, 6,12, 21,7, 27,11, 13,17);
                facet(shadow, 14,18, 27,12, 29,18, 14,25);
                break;
            case "pearl": case "ball": case "snowball":
                if (id.equals("ender_pearl")) metal = 0x30c3b1;
                else if (id.equals("snowball")) metal = 0xe1f4ff;
                else if (id.equals("slime_ball")) metal = 0x91d65b;
                else return false;
                disk(tint(metal,-0.45f), 3,3,26);
                disk(metal, 5,4,20);
                disk(tint(metal,0.7f), 8,7,7);
                break;
            case "apple":
                metal = id.contains("golden") ? 0xfbbf42 : 0xf0575e;
                shape(metal, 16,10, 23,8, 29,13, 28,21, 22,29, 16,27, 10,29, 4,21, 3,13, 9,8);
                facet(tint(metal,0.5f), 6,14, 10,11, 13,12, 8,19);
                facet(tint(metal,-0.25f), 27,13, 26,21, 21,27, 16,25, 22,22);
                line(HANDLE, 16,9, 16,3);
                shape(0x73c878, 17,7, 21,2, 27,2, 24,7);
                break;
            case "bread": case "beef": case "porkchop":
                g.rotate(-0.63,16,16);
                metal = id.equals("bread") ? 0xe8a749 : id.startsWith("cooked") ? 0x9d583a : 0xf98389;
                shape(metal, 0,15, 5,9, 14,6, 25,7, 32,13, 31,20, 24,24, 5,24, 0,20);
                facet(tint(metal,-0.26f), 1,18, 9,21, 28,19, 31,16, 30,20, 23,23, 5,23);
                for (int x : new int[]{8, 15, 22}) line(tint(metal,0.6f), x,9, x+2,14);
                break;
            case "book":
                shape(0x91513d, 3,7, 19,2, 29,10, 29,24, 13,30, 3,23);
                shape(0xffe3b2, 5,19, 21,14, 28,17, 28,23, 13,28, 5,23);
                shape(0xb16d50, 3,7, 19,2, 29,11, 29,16, 13,22, 3,15);
                facet(0xf2b771, 6,8, 9,7, 18,15, 26,12, 26,14, 17,18);
                break;
            case "rocket": case "arrow":
                g.rotate(Math.PI / 4, 16, 16);
                if (form.equals("rocket")) {
                    shape(0xe5eafa, 12,7, 20,7, 20,25, 12,25);
                    shape(0xe35d57, 16,-1, 23,9, 9,9);
                    facet(0xdd4a54, 13,17, 19,11, 19,16, 13,22);
                    facet(0xffbe55, 12,26, 20,26, 16,33);
                } else {
                    shape(HANDLE, 14,5, 18,5, 18,27, 14,27);
                    shape(0xd0dceb, 16,-2, 23,9, 16,7, 9,9);
                    shape(0xe8edf1, 10,25, 16,20, 22,25, 22,32, 16,28, 10,32);
                }
                break;
            case "potion": case "bottle":
                shape(HANDLE, 12,1, 20,1, 20,7, 12,7);
                shape(0xcde0fa, 11,6, 21,6, 20,13, 27,19, 26,26, 21,30, 11,30, 6,26, 5,19, 12,13);
                facet(id.contains("experience") ? 0x9acb65 : 0xae7bdd, 8,20, 24,18, 24,25, 20,28, 12,28, 8,25);
                break;
            case "bucket":
                shape(0xa2b1ca, 4,7, 28,7, 24,27, 8,27);
                facet(0xe2ebfa, 7,12, 10,12, 13,25, 10,25);
                metal = id.contains("water") ? 0x3497f3 : id.contains("lava") ? 0xff862c : 0xececf1;
                shape(metal, 4,7, 9,4, 23,4, 28,7, 24,11, 8,11);
                break;
            case "bow":
                g.rotate(Math.PI / 4, 16, 16);
                shape(HANDLE, 4,0, 12,3, 21,10, 24,16, 21,22, 12,29, 4,32, 16,21, 18,16, 16,11);
                line(0xe5e5ea, 4,1, 4,31);
                break;
            case "stick":
                if (!id.equals("stick")) return false;
                g.rotate(Math.PI / 4, 16, 16);
                shape(HANDLE, 13,0, 19,-1, 18,32, 14,33);
                facet(0xffce8c, 14,1, 16,1, 16,31, 15,31);
                line(0x704933, 16,7, 18,6);
                line(0x704933, 16,24, 18,23);
                break;
            case "star":
                if (!id.equals("nether_star")) return false;
                shape(0xc0ddff, 16,0, 21,11, 32,16, 21,21, 16,32, 11,21, 0,16, 11,11);
                facet(0x99a0f0, 2,16, 12,20, 16,30, 16,16);
                facet(0xfff4b7, 16,2, 20,12, 30,16, 16,16);
                facet(0xffffff, 16,6, 19,13, 26,16, 19,19, 16,26, 13,19, 6,16, 13,13);
                break;
            case "torch":
                g.rotate(Math.PI / 6,16,16);
                shape(HANDLE, 13,11, 19,11, 18,31, 14,31);
                shape(id.startsWith("soul_") ? 0x4fd7ef : 0xff8f3e, 17,0, 23,9, 20,14, 12,14, 9,9, 12,3, 14,6);
                facet(0xffeda2, 17,6, 20,10, 18,13, 14,13, 13,10);
                break;
            case "planks": case "log":
                int wood = id.startsWith("birch") ? 0xe4d7a3 : id.startsWith("spruce") ? 0x805837
                        : id.startsWith("cherry") ? 0xf6c3c1 : id.startsWith("dark_oak") ? 0x573d2b : 0xc9955c;
                cube(wood, tint(wood, 0.23f));
                if ("planks".equals(form)) {
                    for (int y : new int[]{14, 19}) {
                        line(tint(wood,-0.5f), 2,y, 16,y+7);
                        line(tint(wood,-0.6f), 16,y+7, 30,y);
                    }
                } else {
                    facet(wood, 7,9, 16,5, 25,9, 16,13);
                    for (int x : new int[]{5,10,22,27}) line(tint(wood,-0.6f), x,15, x,24);
                }
                break;
            case "box":
                if (!id.endsWith("shulker_box")) return false;
                cube(0x975ebb, 0xc595df);
                line(0x472e5e, 2,17, 16,24);
                line(0x472e5e, 16,24, 30,17);
                facet(0xe2c4fa, 6,17, 11,20, 11,24, 6,21);
                break;
            case "block":
                if (id.equals("grass_block")) cube(0xa16c46, 0x79c466);
                else if (metal != 0xc6d8e9 || id.equals("iron_block")) cube(metal, light);
                else return false;
                break;
            case "stone": cube(0x939cae, 0xb8bfce); break;
            case "dirt": cube(0xa16c46, 0xbf8c60); break;
            case "obsidian": cube(0x43395f, 0x705a91); break;
            case "cobblestone":
                cube(0x9297a2, 0xb7bdc8);
                line(0x4d5564, 2,15, 16,22);
                line(0x4d5564, 16,22, 30,15);
                line(0x4d5564, 7,12, 7,17);
                line(0x4d5564, 12,21, 12,27);
                line(0x4d5564, 23,19, 23,26);
                break;
            default: return false;
        }
        return true;
    }

    private void cube(int side, int top) {
        shape(side, 2,9, 16,2, 30,9, 30,23, 16,30, 2,23);
        facet(tint(side,-0.3f), 16,16, 29,9, 29,23, 16,29);
        facet(top, 3,9, 16,2, 29,9, 16,16);
    }

    private static int material(String id) {
        if (id.startsWith("diamond")) return 0x32d9db;
        if (id.startsWith("emerald")) return 0x39cf89;
        if (id.startsWith("netherite")) return 0x887e92;
        if (id.startsWith("gold")) return 0xffc645;
        if (id.startsWith("copper")) return 0xe68561;
        if (id.startsWith("wood") || id.startsWith("leather")) return 0xc48653;
        if (id.startsWith("stone") || id.startsWith("chain")) return 0x8894a3;
        return 0xc6d8e9;
    }

    private static int tint(int color, float tint) {
        float factor = 1 - Math.abs(tint);
        int bias = tint > 0 ? (int)(255 * tint) : 0;
        return new Color((int)((color >> 16) * factor) + bias,
                (int)(((color >> 8) & 255) * factor) + bias, (int)((color & 255) * factor) + bias).getRGB() & 0xffffff;
    }

    private void ink(int rgb) {
        g.setColor(new Color(ghost ? rgb == OUTLINE ? 0x495066 : 0x353d50 : rgb));
    }

    private void facet(int rgb, int... points) {
        Path2D p = path(points);
        ink(rgb);
        g.fill(p);
    }

    private void shape(int rgb, int... points) {
        Path2D p = path(points);
        ink(rgb);
        g.fill(p);
        ink(OUTLINE);
        g.draw(p);
    }

    private static Path2D path(int... points) {
        Path2D p = new Path2D.Float();
        p.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) p.lineTo(points[i], points[i+1]);
        p.closePath();
        return p;
    }

    private void disk(int rgb, int x, int y, int diameter) {
        ink(rgb);
        g.fillOval(x, y, diameter, diameter);
    }

    private void line(int rgb, int... points) {
        ink(rgb);
        g.drawLine(points[0], points[1], points[2], points[3]);
    }
}
