package codes.castled.allium.pack;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps the archived Spawner Changer geometry compatible with older client model readers. */
final class LegacySpawnerModel {
    static final String MODERN_OVERLAY = "spawnercraft_model_1_21_11";
    static final int MODERN_FORMAT = 75;

    private LegacySpawnerModel() {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> modern(String json, String texture) {
        Map<String, Object> model = Json.parseObject(json);
        Map<String, Object> textures = (Map<String, Object>) model.get("textures");
        textures.replaceAll((layer, original) -> texture);
        return model;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> legacy(Map<String, Object> modern) {
        Map<String, Object> model = Json.parseObject(Json.write(modern));
        model.remove("format_version");
        if (model.get("display") instanceof Map<?, ?> display) display.remove("on_shelf");
        for (Object element : (List<?>) model.get("elements")) rebaseElement((Map<String, Object>) element);
        return model;
    }

    private record Vec3i(int x, int y, int z) {
        Vec3i negate() { return new Vec3i(-x, -y, -z); }
    }

    private record FaceBasis(Vec3i normal, Vec3i u, Vec3i v) {}

    private static final Map<String, FaceBasis> FACES = new LinkedHashMap<>();
    private static final Map<Vec3i, String> FACE_NAMES = new HashMap<>();

    static {
        FACES.put("down", new FaceBasis(new Vec3i(0, -1, 0), new Vec3i(1, 0, 0), new Vec3i(0, 0, -1)));
        FACES.put("up", new FaceBasis(new Vec3i(0, 1, 0), new Vec3i(1, 0, 0), new Vec3i(0, 0, 1)));
        FACES.put("north", new FaceBasis(new Vec3i(0, 0, -1), new Vec3i(-1, 0, 0), new Vec3i(0, -1, 0)));
        FACES.put("south", new FaceBasis(new Vec3i(0, 0, 1), new Vec3i(1, 0, 0), new Vec3i(0, -1, 0)));
        FACES.put("west", new FaceBasis(new Vec3i(-1, 0, 0), new Vec3i(0, 0, 1), new Vec3i(0, -1, 0)));
        FACES.put("east", new FaceBasis(new Vec3i(1, 0, 0), new Vec3i(0, 0, -1), new Vec3i(0, -1, 0)));
        for (var e : FACES.entrySet()) FACE_NAMES.put(e.getValue().normal(), e.getKey());
    }

    private static double[][] rotation(char axis, double degrees) {
        double rad = Math.toRadians(degrees);
        double sin = Math.sin(rad), cos = Math.cos(rad);
        return switch (axis) {
            case 'x' -> new double[][]{{1, 0, 0}, {0, cos, -sin}, {0, sin, cos}};
            case 'y' -> new double[][]{{cos, 0, sin}, {0, 1, 0}, {-sin, 0, cos}};
            case 'z' -> new double[][]{{cos, -sin, 0}, {sin, cos, 0}, {0, 0, 1}};
            default -> throw new IllegalArgumentException("Unknown axis: " + axis);
        };
    }

    private static double[][] multiply(double[][] left, double[][] right) {
        double[][] out = new double[3][3];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                out[r][c] = left[r][0] * right[0][c] + left[r][1] * right[1][c] + left[r][2] * right[2][c];
            }
        }
        return out;
    }

    private static double[] transform(int[][] matrix, double[] vec) {
        return new double[]{
                matrix[0][0] * vec[0] + matrix[0][1] * vec[1] + matrix[0][2] * vec[2],
                matrix[1][0] * vec[0] + matrix[1][1] * vec[1] + matrix[1][2] * vec[2],
                matrix[2][0] * vec[0] + matrix[2][1] * vec[1] + matrix[2][2] * vec[2]
        };
    }

    private static Vec3i transform(int[][] matrix, Vec3i vec) {
        return new Vec3i(
                matrix[0][0] * vec.x() + matrix[0][1] * vec.y() + matrix[0][2] * vec.z(),
                matrix[1][0] * vec.x() + matrix[1][1] * vec.y() + matrix[1][2] * vec.z(),
                matrix[2][0] * vec.x() + matrix[2][1] * vec.y() + matrix[2][2] * vec.z()
        );
    }

    private static boolean validSignedPermutation(int[][] m) {
        for (int i = 0; i < 3; i++) {
            int rowSum = Math.abs(m[i][0]) + Math.abs(m[i][1]) + Math.abs(m[i][2]);
            int colSum = Math.abs(m[0][i]) + Math.abs(m[1][i]) + Math.abs(m[2][i]);
            if (rowSum != 1 || colSum != 1) return false;
        }
        return true;
    }

    private static double num(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0.0;
    }

    private static double round6(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }

    @SuppressWarnings("unchecked")
    private static void rebaseElement(Map<String, Object> element) {
        Map<String, Object> rot = (Map<String, Object>) element.get("rotation");
        if (rot == null) return;
        if (rot.containsKey("axis")) {
            double ang = num(rot.get("angle"));
            if (ang == -45 || ang == -22.5 || ang == 0 || ang == 22.5 || ang == 45) return;
        }
        double rx = 0, ry = 0, rz = 0;
        if (rot.containsKey("axis")) {
            String ax = String.valueOf(rot.get("axis"));
            double ang = num(rot.get("angle"));
            if ("x".equals(ax)) rx = ang;
            else if ("y".equals(ax)) ry = ang;
            else if ("z".equals(ax)) rz = ang;
        } else {
            rx = num(rot.get("x"));
            ry = num(rot.get("y"));
            rz = num(rot.get("z"));
        }
        double[][] authored = multiply(rotation('z', rz), multiply(rotation('y', ry), rotation('x', rx)));

        char chosenAxis = 0;
        double chosenAngle = 0;
        int[][] snapped = null;
        double[] angles = {0, -45, 45, -22.5, 22.5};
        char[] axes = {'x', 'y', 'z'};
        outer:
        for (double angle : angles) {
            for (char axis : axes) {
                double[][] basis = multiply(rotation(axis, -angle), authored);
                int[][] candidate = new int[3][3];
                double maxDiff = 0;
                for (int r = 0; r < 3; r++) {
                    for (int c = 0; c < 3; c++) {
                        candidate[r][c] = (int) Math.round(basis[r][c]);
                        maxDiff = Math.max(maxDiff, Math.abs(basis[r][c] - candidate[r][c]));
                    }
                }
                if (!validSignedPermutation(candidate)) continue;
                if (maxDiff <= 0.045) {
                    chosenAxis = axis;
                    chosenAngle = angle;
                    snapped = candidate;
                    break outer;
                }
            }
        }
        if (snapped == null) {
            throw new IllegalArgumentException("Unsupported legacy spawner changer rotation: " + rot);
        }

        List<Number> originList = (List<Number>) rot.get("origin");
        double[] origin = {originList.get(0).doubleValue(), originList.get(1).doubleValue(), originList.get(2).doubleValue()};
        double[] from = corner((List<Number>) element.get("from"), origin, snapped);
        double[] to = corner((List<Number>) element.get("to"), origin, snapped);
        List<Double> newFrom = List.of(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.min(from[2], to[2]));
        List<Double> newTo = List.of(Math.max(from[0], to[0]), Math.max(from[1], to[1]), Math.max(from[2], to[2]));
        for (double n : newFrom) if (n < -16 || n > 32) throw new IllegalArgumentException("Legacy spawner changer element exceeds Minecraft's box bounds");
        for (double n : newTo) if (n < -16 || n > 32) throw new IllegalArgumentException("Legacy spawner changer element exceeds Minecraft's box bounds");
        element.put("from", newFrom);
        element.put("to", newTo);

        Map<String, Object> newRot = new LinkedHashMap<>();
        newRot.put("origin", originList);
        newRot.put("axis", String.valueOf(chosenAxis));
        newRot.put("angle", chosenAngle == Math.rint(chosenAngle) ? (int) chosenAngle : chosenAngle);
        element.put("rotation", newRot);

        Map<String, Object> oldFaces = (Map<String, Object>) element.get("faces");
        Map<String, Object> newFaces = new LinkedHashMap<>();
        for (var e : oldFaces.entrySet()) {
            FaceBasis basis = FACES.get(e.getKey());
            String newName = FACE_NAMES.get(transform(snapped, basis.normal()));
            FaceBasis targetBasis = FACES.get(newName);
            List<Vec3i> directions = List.of(targetBasis.u(), targetBasis.v(), targetBasis.u().negate(), targetBasis.v().negate());
            int turn = directions.indexOf(transform(snapped, basis.u())) * 90;
            Map<String, Object> face = (Map<String, Object>) e.getValue();
            if (turn != 0) {
                int existing = face.get("rotation") instanceof Number n ? n.intValue() : 0;
                face.put("rotation", (existing + turn) % 360);
            }
            newFaces.put(newName, face);
        }
        element.put("faces", newFaces);
    }

    private static double[] corner(List<Number> point, double[] origin, int[][] snapped) {
        double[] diff = {point.get(0).doubleValue() - origin[0], point.get(1).doubleValue() - origin[1], point.get(2).doubleValue() - origin[2]};
        double[] offset = transform(snapped, diff);
        return new double[]{round6(origin[0] + offset[0]), round6(origin[1] + offset[1]), round6(origin[2] + offset[2])};
    }

}
