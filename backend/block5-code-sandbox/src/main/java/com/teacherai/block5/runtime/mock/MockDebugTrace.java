package com.teacherai.block5.runtime.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fixed teaching traces. Source matching only selects a trace and never runs code.
 *
 * <p>内置两条教学轨迹（单链表逐结点累加 / 数组求和），并对其余任意 customCode
 * 提供逐行的通用模拟：按赋值语句推演局部变量、按 print 语句生成标准输出，
 * 仅用于零依赖的课堂演示，不执行任何真实代码。</p>
 */
record MockDebugTrace(List<Frame> frames, Map<String, String> finalLocals, String finalOutput) {

    private static final int MAX_VALUE_LEN = 200;
    /** 简单赋值：name = expr（排除 == 比较）。 */
    private static final Pattern ASSIGN = Pattern.compile("^([A-Za-z_]\\w*)\\s*=\\s*(?!=)(.+)$");
    /** 简单 print：print(expr)。 */
    private static final Pattern PRINT = Pattern.compile("^print\\((.+)\\)$");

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
            String normalized = source == null ? "" : source.replace("\r\n", "\n").stripTrailing();
            if (!normalized.isEmpty()) {
                if (LINKED_LIST.equals(normalized)) {
                    return linkedList(true);
                }
                if (LINKED_LIST.replace("total += curr.val", "total = curr.val").equals(normalized)) {
                    return linkedList(false);
                }
                if (ARRAY.equals(normalized)) {
                    return array();
                }
            }
        }
        return generic(source);
    }

    /**
     * 通用逐行模拟：为任意 customCode（含单变量对照变体）提供稳定的暂停点、逐步变化的
     * 局部变量与标准输出增量，保证没有 codeBlockId 时代码仍可单步演示。
     */
    private static MockDebugTrace generic(String source) {
        List<String> lines = source == null
                ? List.of()
                : Arrays.asList(source.replace("\r\n", "\n").split("\\R", -1));
        List<Frame> frames = new ArrayList<>();
        Map<String, String> vars = new LinkedHashMap<>();
        StringBuilder pending = new StringBuilder();
        for (int index = 0; index < lines.size(); index++) {
            String raw = lines.get(index);
            if (raw.isBlank()) {
                continue;
            }
            // 暂停点快照：当前行执行前的可见局部变量与已产生的输出
            frames.add(new Frame(index + 1, new LinkedHashMap<>(vars), pending.toString()));
            pending.setLength(0);
            String trimmed = raw.strip();
            Matcher assign = ASSIGN.matcher(trimmed);
            if (assign.matches()) {
                vars.put(assign.group(1), truncate(assign.group(2).strip()));
            }
            Matcher print = PRINT.matcher(trimmed);
            if (print.matches()) {
                pending.append(render(print.group(1).strip(), vars)).append('\n');
            }
        }
        Map<String, String> finals = new LinkedHashMap<>(vars);
        return new MockDebugTrace(frames, finals, pending.toString());
    }

    private static String render(String expr, Map<String, String> vars) {
        String e = expr.strip();
        if (e.length() >= 2) {
            char quote = e.charAt(0);
            if ((quote == '"' || quote == '\'') && e.charAt(e.length() - 1) == quote) {
                return e.substring(1, e.length() - 1);
            }
        }
        if (vars.containsKey(e)) {
            return vars.get(e);
        }
        return e;
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_VALUE_LEN ? value : value.substring(0, MAX_VALUE_LEN);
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
