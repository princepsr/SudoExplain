import java.util.*;

// Three small demos for the RAG post.
// They use plain word matching, not embeddings, so they need no
// libraries. The failures they show are the same kind.
// Run: java RagDemo.java
public class RagDemo {

    static final Set<String> STOP = Set.of("a", "i", "my", "the", "is",
            "of", "to", "for", "in", "do", "can", "get", "what",
            "are", "how", "when", "who", "after", "we", "it");

    static Set<String> words(String text) {
        Set<String> out = new HashSet<>();
        for (String w : text.toLowerCase().split("[^a-z0-9]+")) {
            if (!w.isEmpty() && !STOP.contains(w)) out.add(w);
        }
        return out;
    }

    // Score = how many question words appear in the chunk.
    static int score(String question, String chunk) {
        Set<String> q = words(question);
        q.retainAll(words(chunk));
        return q.size();
    }

    static int best(String question, List<String> chunks) {
        int bestIndex = -1, bestScore = 0;
        for (int i = 0; i < chunks.size(); i++) {
            int s = score(question, chunks.get(i));
            if (s > bestScore) { bestScore = s; bestIndex = i; }
        }
        return bestIndex; // -1 means nothing matched
    }

    public static void main(String[] args) {
        // Demo 1: a chunk that cuts the meaning.
        String policy = "Refunds are available within 30 days "
                + "of purchase, except for opened software.";
        String[] w = policy.split(" ");
        String chunk1 = String.join(" ", Arrays.copyOfRange(w, 0, 6));
        String chunk2 = String.join(" ", Arrays.copyOfRange(w, 6, w.length));
        System.out.println("Demo 1: chunks of 6 words");
        System.out.println("  chunk 1: " + chunk1);
        System.out.println("  chunk 2: " + chunk2);
        System.out.println("  If only chunk 1 is retrieved, the exception is lost.");

        // Demo 2: a test set that is too easy.
        List<String> chunks = List.of(
                "Refund window: annual plans can be refunded within 30 days.",
                "Shipping: orders ship within 2 business days.",
                "Support hours: weekdays 9 to 5.",
                "Password reset: use the reset link on the login page.");
        String[][] easy = {
                {"What is the refund window for annual plans?", "0"},
                {"How fast do orders ship?", "1"},
                {"What are the support hours?", "2"},
                {"How do I use the reset link?", "3"}};
        String[][] real = {
                {"can I get my money back after a year?", "0"},
                {"my payment went through but I want it returned", "0"},
                {"who do I call when something breaks?", "2"},
                {"I forgot my password", "3"}};
        System.out.println();
        System.out.println("Demo 2: does the right chunk come first?");
        System.out.println("  questions copied from the documents: "
                + hits(easy, chunks) + " of " + easy.length);
        System.out.println("  questions in the users' own words:   "
                + hits(real, chunks) + " of " + real.length);

        // Demo 3: check that every cited source was really sent.
        Set<Integer> sent = Set.of(1, 2, 3, 4, 5);
        int[] cited = {3, 7};
        System.out.println();
        System.out.println("Demo 3: sent chunks 1 to 5, the answer cites 3 and 7");
        for (int c : cited) {
            System.out.println("  [" + c + "] "
                    + (sent.contains(c) ? "ok" : "NOT SENT: reject the answer"));
        }
    }

    static int hits(String[][] tests, List<String> chunks) {
        int n = 0;
        for (String[] t : tests) {
            if (best(t[0], chunks) == Integer.parseInt(t[1])) n++;
        }
        return n;
    }
}
