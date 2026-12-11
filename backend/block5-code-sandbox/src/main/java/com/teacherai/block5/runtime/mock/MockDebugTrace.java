package com.teacherai.block5.runtime.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Fixed teaching traces. Source matching only selects a trace and never runs code. */
record MockDebugTrace(List<Frame> frames, Map<String, String> finalLocals, String finalOutput) {
    private static final String LINKED_LIST = """
            class Node:
                def __init__(self, val, nxt=None):
                    self.val = val
                    self.next = nxt

            head = Node(10, Node(20, Node(30)))
            curr = head
            total = 0
            while curr is not None:
                total += curr.val
                print("visit:", curr.val, "total:", total)
                curr = curr.next
            print("done, sum =", total)
            """.stripTrailing();
    private static final String ARRAY = """
            nums = [10, 20, 30, 40]
            total = 0
            for i, val in enumerate(nums):
                total = total + val
                print(f"step {i}: val={val}, total={total}")
            print("final total =", total)
            """.stripTrailing();

    record Frame(int line, Map<String, String> locals, String outputBefore) {
        Frame(int line, Map<String, String> locals) {
            this(line, locals, "");
        }
    }

    static MockDebugTrace forSource(String language, String source) {
        if ("python".equalsIgnoreCase(language)) {
            String normalized = source.replace("\r\n", "\n").stripTrailing();
            if (LINKED_LIST.equals(normalized)) return linkedList(true);
            if (LINKED_LIST.replace("total += curr.val", "total = curr.val").equals(normalized)) {
                return linkedList(false);
            }
            if (ARRAY.equals(normalized)) return array();
        }
        List<String> lines = Arrays.asList(source.split("\\R", -1));
        List<Frame> frames = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            if (!lines.get(index).isBlank()) {
                frames.add(new Frame(index + 1, Map.of()));
            }
        }
        return new MockDebugTrace(frames, Map.of(), "");
    }

    private static MockDebugTrace linkedList(boolean accumulate) {
        List<Frame> frames = new ArrayList<>();
        frames.add(new Frame(1, Map.of()));
        frames.add(new Frame(6, Map.of()));
        frames.add(new Frame(7, Map.of("head", "Node(10)")));
        frames.add(new Frame(8, linkedLocals("Node(10)", null)));
        int total = 0;
        for (int value : List.of(10, 20, 30)) {
            String curr = "Node(" + value + ")";
            var before = linkedLocals(curr, total);
            frames.add(new Frame(9, before));
            frames.add(new Frame(10, before));
            total = accumulate ? total + value : value;
            var after = linkedLocals(curr, total);
            frames.add(new Frame(11, after));
            frames.add(new Frame(12, after, "visit: " + value + " total: " + total + "\n"));
        }
        var finalLocals = linkedLocals("None", total);
        frames.add(new Frame(9, finalLocals));
        frames.add(new Frame(13, finalLocals));
        return new MockDebugTrace(frames, finalLocals, "done, sum = " + total + "\n");
    }

    private static Map<String, String> linkedLocals(String curr, Integer total) {
        return total == null ? Map.of("head", "Node(10)", "curr", curr)
                : Map.of("head", "Node(10)", "curr", curr, "total", total.toString());
    }

    private static MockDebugTrace array() {
        List<Frame> frames = new ArrayList<>();
        Map<String, String> nums = Map.of("nums", "[10, 20, 30, 40]");
        frames.add(new Frame(1, Map.of()));
        frames.add(new Frame(2, nums));
        int total = 0;
        int index = 0;
        String output = "";
        Map<String, String> locals = Map.of("nums", nums.get("nums"), "total", "0");
        for (int value : List.of(10, 20, 30, 40)) {
            frames.add(new Frame(3, locals, output));
            frames.add(new Frame(4, arrayLocals(nums, index, value, total)));
            total += value;
            locals = arrayLocals(nums, index, value, total);
            frames.add(new Frame(5, locals));
            output = "step " + index + ": val=" + value + ", total=" + total + "\n";
            index++;
        }
        frames.add(new Frame(3, locals, output));
        frames.add(new Frame(6, locals));
        return new MockDebugTrace(frames, locals, "final total = " + total + "\n");
    }

    private static Map<String, String> arrayLocals(Map<String, String> nums, int index, int value, int total) {
        return Map.of("nums", nums.get("nums"), "i", Integer.toString(index),
                "val", Integer.toString(value), "total", Integer.toString(total));
    }
}
