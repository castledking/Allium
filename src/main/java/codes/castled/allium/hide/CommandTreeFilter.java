package codes.castled.allium.hide;

import com.github.retrooper.packetevents.protocol.chat.Node;
import com.github.retrooper.packetevents.protocol.chat.Parsers;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import java.util.*;
import java.util.function.Predicate;

/** Copies and compacts the graph: detached nodes must not remain enumerable in the packet. */
public final class CommandTreeFilter {
    public record Tree(List<Node> nodes,int root) {}
    private CommandTreeFilter(){}
    public static Tree filter(List<Node> source,int root,Predicate<String> visible,Set<String> serverSuggestedRoots){
        return filter(source,root,visible,serverSuggestedRoots,Set.of());
    }

    public static Tree filter(List<Node> source,int root,Predicate<String> visible,Set<String> serverSuggestedRoots,
                              Set<String> feedbackRoots){
        return filter(source,root,visible,serverSuggestedRoots,feedbackRoots,false);
    }

    public static Tree filter(List<Node> source,int root,Predicate<String> visible,Set<String> serverSuggestedRoots,
                              Set<String> feedbackRoots,boolean modernStringType){
        if(source==null||source.isEmpty()||source.size()>100_000||root<0||root>=source.size())throw new IllegalArgumentException("invalid command graph");
        var nodes=new ArrayList<Node>();for(Node node:source){if(node==null)throw new IllegalArgumentException("null command node");nodes.add(copy(node));}
        Node entry=nodes.get(root);var kept=new ArrayList<Integer>();
        var missingFeedback=new LinkedHashSet<>(feedbackRoots);
        for(int child:entry.getChildren()){
            if(child<0||child>=nodes.size())throw new IllegalArgumentException("invalid command child");Node n=nodes.get(child);String label=n.getName().orElse("");
            if((n.getFlags()&Node.TYPE_MASK)!=Node.TYPE_LITERAL||label.isEmpty()||!visible.test(label))continue;
            kept.add(child);
            String normalized=label.toLowerCase(Locale.ROOT);
            if(feedbackRoots.contains(normalized)){
                missingFeedback.remove(normalized);
                restrictArguments(nodes,n,false,modernStringType);
            }else if(serverSuggestedRoots.contains(HidePolicy.rootOfPath(label))||serverSuggestedRoots.contains(HidePolicy.plainOfPath(HidePolicy.rootOfPath(label)))||hasRedirect(nodes,child)){
                restrictArguments(nodes,n,true,modernStringType);
            }
        }
        // Bukkit's command-send event can only remove existing roots. Advertise the configured
        // labels omitted by native permissions here, with no argument suggestions or redirects.
        for(String label:missingFeedback){
            if(!visible.test(label))continue;
            var command=new Node((byte)(Node.TYPE_LITERAL|Node.FLAG_EXECUTABLE),new ArrayList<>(),0,label,(Integer)null,null,null);
            kept.add(nodes.size());
            nodes.add(command);
            restrictArguments(nodes,command,false,modernStringType);
        }
        entry.setChildren(kept);
        var reachable=new LinkedHashSet<Integer>();var queue=new ArrayDeque<Integer>();queue.add(root);
        while(!queue.isEmpty()){
            int index=queue.remove();if(index<0||index>=nodes.size())throw new IllegalArgumentException("invalid command reference");if(!reachable.add(index))continue;
            Node n=nodes.get(index);queue.addAll(n.getChildren());if((n.getFlags()&Node.FLAG_REDIRECT)!=0)queue.add(n.getRedirectNodeIndex());
        }
        Map<Integer,Integer> indices=new HashMap<>();for(int old:reachable)indices.put(old,indices.size());var out=new ArrayList<Node>();
        for(int old:reachable){Node n=nodes.get(old);n.setChildren(n.getChildren().stream().map(indices::get).toList());if((n.getFlags()&Node.FLAG_REDIRECT)!=0)n.setRedirectNodeIndex(indices.get(n.getRedirectNodeIndex()));out.add(n);}
        return new Tree(List.copyOf(out),indices.get(root));
    }
    private static void restrictArguments(List<Node> nodes,Node command,boolean askServer,boolean modernStringType){
        byte flags=(byte)(Node.TYPE_ARGUMENT|Node.FLAG_EXECUTABLE|(askServer?Node.FLAG_CUSTOM_SUGGESTIONS:0));
        int args=nodes.size();
        // 26.4: brigadier:string no longer exists in PE's registry (writes id -1, breaking
        // Mojang clients); use the registered greedy_string parser with no properties there.
        // (Resolved by name so this compiles against older PE APIs that lack the constant.)
        var greedy = modernStringType ? Parsers.getByName("greedy_string") : null;
        nodes.add(new Node(flags,new ArrayList<>(),0,"args",
                greedy!=null?greedy:Parsers.BRIGADIER_STRING,
                greedy!=null?null:List.<Object>of(2),
                askServer?new ResourceLocation("minecraft:ask_server"):null));
        command.setChildren(new ArrayList<>(List.of(args)));
        command.setFlags((byte)((command.getFlags()&~Node.FLAG_REDIRECT)|(askServer?0:Node.FLAG_EXECUTABLE)));
        command.setRedirectNodeIndex(0);
    }
    private static boolean hasRedirect(List<Node> nodes,int start){
        var seen=new HashSet<Integer>();var pending=new ArrayDeque<Integer>();pending.add(start);
        while(!pending.isEmpty()){int i=pending.remove();if(i<0||i>=nodes.size())throw new IllegalArgumentException("invalid command reference");if(!seen.add(i))continue;Node n=nodes.get(i);if((n.getFlags()&Node.FLAG_REDIRECT)!=0)return true;pending.addAll(n.getChildren());}return false;
    }
    private static Node copy(Node node){return new Node(node.getFlags(),new ArrayList<>(node.getChildren()),node.getRedirectNodeIndex(),node.getName().orElse(null),node.getParser().orElse(null),node.getProperties().map(ArrayList::new).orElse(null),node.getSuggestionsType().orElse(null));}
}
