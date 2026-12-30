package codes.castled.allium.explosion;

public enum MeteorType {
    FIRE("&6"), ICE("&b"), VOID("&5");

    private final String color;

    MeteorType(String color) {
        this.color = color;
    }

    public String color() {
        return color;
    }
}
