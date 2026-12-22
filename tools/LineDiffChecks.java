package dev.vklab.lab;

import java.util.Random;

/** Host-side checks for the exact comparison used by the filename tab. */
public final class LineDiffChecks {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static String sample(Random random) {
        String[] tokens = {"", "x", "y", "x ", "\r", "💡", "变更"};
        StringBuilder text = new StringBuilder();
        for (int n = random.nextInt(18); n > 0; n--) {
            text.append(tokens[random.nextInt(tokens.length)]);
            if (n > 1 || random.nextBoolean()) text.append('\n');
        }
        return text.toString();
    }

    // Independent edit count by longest common subsequence for small inputs.
    private static int distance(String oldText, String newText) {
        String[] a = oldText.isEmpty() ? new String[0] : oldText.split("(?<=\n)");
        String[] b = newText.isEmpty() ? new String[0] : newText.split("(?<=\n)");
        int[] row = new int[b.length + 1];
        for (String line : a) {
            int diagonal = 0;
            for (int j = 1; j <= b.length; j++) {
                int above = row[j];
                row[j] = line.equals(b[j - 1]) ? diagonal + 1 : Math.max(above, row[j - 1]);
                diagonal = above;
            }
        }
        return a.length + b.length - 2 * row[b.length];
    }

    private static void verify(String oldText, String newText, boolean coarse) {
        LineDiff diff = new LineDiff(oldText, newText);
        require(diff.coarse == coarse);
        int[] old = diff.before.offsets, next = diff.after.offsets;
        int x = 0, y = 0, removed = 0, added = 0;
        StringBuilder rebuilt = new StringBuilder();
        for (var edit : diff.edits) {
            require(x <= edit.oldStart() && y <= edit.newStart());
            require(edit.oldStart() - x == edit.newStart() - y);
            rebuilt.append(oldText, old[x], old[edit.oldStart()]);
            rebuilt.append(newText, next[edit.newStart()], next[edit.newEnd()]);
            x = edit.oldEnd();
            y = edit.newEnd();
            removed += x - edit.oldStart();
            added += y - edit.newStart();
        }
        rebuilt.append(oldText, old[x], oldText.length());
        require(newText.contentEquals(rebuilt));
        require(removed == diff.removed && added == diff.added);
        if (!coarse) require(removed + added == distance(oldText, newText));
    }

    public static void main(String[] args) {
        Random random = new Random(20261222);
        for (int i = 0; i < 50000; i++) verify(sample(random), sample(random), false);
        verify("a\n".repeat(300), "b\n".repeat(300), true);
        verify("", "new file\n", false);
        verify("last line", "last line\n", false);
        verify("a\r\n", "a\n", false);
        try {
            new LineDiff("", "\n".repeat(250001));
            throw new AssertionError("line limit not enforced");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("25"));
        }
        System.out.println("PASS 50000 random pairs, edit counts, reconstruction, EOF, CRLF, large rewrite and line cap");
    }
}
