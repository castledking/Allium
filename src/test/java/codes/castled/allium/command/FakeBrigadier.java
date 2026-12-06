package codes.castled.allium.command;

import org.bukkit.command.CommandSender;
import org.bukkit.command.defaults.BukkitCommand;

import java.util.List;

/** Test-only stand-ins shaped like Paper's VanillaCommandWrapper and Brigadier nodes, for other packages. */
public final class FakeBrigadier {

    private FakeBrigadier() {
    }

    public static final class Node {
        private final String name;
        private final Object command;
        private final List<Node> children;

        public Node(String name, Object command, List<Node> children) {
            this.name = name;
            this.command = command;
            this.children = children;
        }

        public String getName() { return name; }
        public Node getRedirect() { return null; }
        public Object getCommand() { return command; }
        public List<Node> getChildren() { return children; }
    }

    /** A wrapper whose node runs {@code executor}; Paper gives each alias its own copy like this. */
    public static final class Wrapper extends BukkitCommand {
        public final Node vanillaCommand;

        public Wrapper(String label, Object executor) {
            super(label);
            this.vanillaCommand = new Node(label, executor, List.of());
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }
}
