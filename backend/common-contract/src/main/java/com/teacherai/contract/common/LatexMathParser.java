package com.teacherai.contract.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 共享的递归平衡括号 LaTeX 分词与渲染引擎（位于 common-contract）：
 * <ul>
 *     <li>严格按完整命令名分词（例如 {@code \rightarrow} 绝不会被错误拆成 {@code \right} + {@code arrow}）；</li>
 *     <li>递归解析任意层数嵌套的 {@code \frac{...}{...}}、{@code \sqrt[n]{...}}、上下标、括号分组、绝对值与求和/积分；</li>
 *     <li>多字符运算符（{@code !=}、{@code <=}、{@code >=}、{@code ->}、{@code =>}）严格优先于单字符运算符；</li>
 *     <li>为 HTML 离线导出、DOCX/PPTX Unicode 排版、中文 TTS/Web Speech 朗读提供语义完全一致的输出。</li>
 * </ul>
 */
public final class LatexMathParser {

    private static final Map<String, String> SMALL_CN_NUM = Map.ofEntries(
            Map.entry("0", "零"), Map.entry("1", "一"), Map.entry("2", "二"), Map.entry("3", "三"),
            Map.entry("4", "四"), Map.entry("5", "五"), Map.entry("6", "六"), Map.entry("7", "七"),
            Map.entry("8", "八"), Map.entry("9", "九"), Map.entry("10", "十"), Map.entry("12", "十二"),
            Map.entry("100", "一百")
    );

    private static final Set<String> LAYOUT_CMDS = Set.of(
            "left", "right", "big", "Big", "bigg", "Bigg", "displaystyle", "textstyle", "limits"
    );

    private static final Set<String> TEXT_CMDS = Set.of(
            "text", "mathrm", "mathbf", "mathit", "operatorname", "textbf", "textit", "rm", "bf"
    );

    private static final Map<String, String> SPEECH_CMD_MAP = Map.ofEntries(
            Map.entry("times", "乘以"), Map.entry("cdot", "乘以"), Map.entry("div", "除以"),
            Map.entry("pm", "正负"), Map.entry("mp", "负正"),
            Map.entry("leq", "小于等于"), Map.entry("le", "小于等于"),
            Map.entry("geq", "大于等于"), Map.entry("ge", "大于等于"),
            Map.entry("neq", "不等于"), Map.entry("ne", "不等于"),
            Map.entry("approx", "约等于"), Map.entry("equiv", "恒等于"),
            Map.entry("infty", "无穷大"), Map.entry("because", "因为"), Map.entry("therefore", "所以"),
            Map.entry("rightarrow", "推出"), Map.entry("to", "趋近于"), Map.entry("Rightarrow", "推出"),
            Map.entry("leftarrow", "向左箭头"), Map.entry("Leftarrow", "由右推出"),
            Map.entry("leftrightarrow", "等价于"), Map.entry("Leftrightarrow", "等价于"),
            Map.entry("in", "属于"), Map.entry("notin", "不属于"),
            Map.entry("subset", "真包含于"), Map.entry("subseteq", "包含于"),
            Map.entry("cup", "并"), Map.entry("cap", "交"),
            Map.entry("alpha", "阿尔法"), Map.entry("beta", "贝塔"), Map.entry("gamma", "伽马"),
            Map.entry("delta", "德尔塔"), Map.entry("Delta", "德尔塔"),
            Map.entry("epsilon", "艾普西隆"), Map.entry("varepsilon", "艾普西隆"),
            Map.entry("theta", "西塔"), Map.entry("lambda", "拉姆达"), Map.entry("mu", "缪"),
            Map.entry("pi", "派"), Map.entry("sigma", "西格玛"), Map.entry("Sigma", "西格玛"),
            Map.entry("phi", "斐"), Map.entry("varphi", "斐"),
            Map.entry("omega", "欧米伽"), Map.entry("Omega", "欧米伽"),
            Map.entry("sin", "正弦"), Map.entry("cos", "余弦"), Map.entry("tan", "正切"),
            Map.entry("log", "对数"), Map.entry("ln", "自然对数"), Map.entry("lim", "极限"),
            Map.entry("max", "最大值"), Map.entry("min", "最小值"),
            Map.entry("gcd", "最大公因数"), Map.entry("lcm", "最小公倍数"),
            Map.entry("angle", "角"), Map.entry("triangle", "三角形"),
            Map.entry("perp", "垂直于"), Map.entry("parallel", "平行于"),
            Map.entry("circ", "度"), Map.entry("degree", "度"),
            Map.entry("quad", ""), Map.entry("qquad", ""),
            Map.entry(",", ""), Map.entry(";", ""), Map.entry(":", ""), Map.entry("!", ""), Map.entry(" ", "")
    );

    private static final Map<String, String> UNICODE_CMD_MAP = Map.ofEntries(
            Map.entry("times", "×"), Map.entry("cdot", "·"), Map.entry("div", "÷"),
            Map.entry("pm", "±"), Map.entry("mp", "∓"),
            Map.entry("leq", "≤"), Map.entry("le", "≤"),
            Map.entry("geq", "≥"), Map.entry("ge", "≥"),
            Map.entry("neq", "≠"), Map.entry("ne", "≠"),
            Map.entry("approx", "≈"), Map.entry("equiv", "≡"),
            Map.entry("infty", "∞"), Map.entry("because", "∵"), Map.entry("therefore", "∴"),
            Map.entry("rightarrow", "→"), Map.entry("to", "→"), Map.entry("Rightarrow", "⇒"),
            Map.entry("leftarrow", "←"), Map.entry("Leftarrow", "⇐"),
            Map.entry("leftrightarrow", "↔"), Map.entry("Leftrightarrow", "⇔"),
            Map.entry("in", "∈"), Map.entry("notin", "∉"),
            Map.entry("subset", "⊂"), Map.entry("subseteq", "⊆"),
            Map.entry("cup", "∪"), Map.entry("cap", "∩"),
            Map.entry("alpha", "α"), Map.entry("beta", "β"), Map.entry("gamma", "γ"),
            Map.entry("delta", "δ"), Map.entry("Delta", "Δ"),
            Map.entry("epsilon", "ε"), Map.entry("varepsilon", "ε"),
            Map.entry("theta", "θ"), Map.entry("lambda", "λ"), Map.entry("mu", "μ"),
            Map.entry("pi", "π"), Map.entry("sigma", "σ"), Map.entry("Sigma", "Σ"),
            Map.entry("phi", "φ"), Map.entry("varphi", "φ"),
            Map.entry("omega", "ω"), Map.entry("Omega", "Ω"),
            Map.entry("sum", "∑"), Map.entry("prod", "∏"), Map.entry("int", "∫"),
            Map.entry("angle", "∠"), Map.entry("triangle", "△"),
            Map.entry("perp", "⊥"), Map.entry("parallel", "∥"),
            Map.entry("circ", "°"), Map.entry("degree", "°"),
            Map.entry("sin", "sin"), Map.entry("cos", "cos"), Map.entry("tan", "tan"),
            Map.entry("log", "log"), Map.entry("ln", "ln"), Map.entry("lim", "lim"),
            Map.entry("max", "max"), Map.entry("min", "min"),
            Map.entry("gcd", "gcd"), Map.entry("lcm", "lcm"),
            Map.entry("quad", " "), Map.entry("qquad", "  "),
            Map.entry(",", " "), Map.entry(";", " "), Map.entry(":", " "), Map.entry("!", ""), Map.entry(" ", " "),
            Map.entry("%", "%"), Map.entry("{", "{"), Map.entry("}", "}"), Map.entry("|", "|")
    );

    private static final Map<Character, String> UNICODE_SUPERSCRIPTS = Map.ofEntries(
            Map.entry('0', "⁰"), Map.entry('1', "¹"), Map.entry('2', "²"), Map.entry('3', "³"),
            Map.entry('4', "⁴"), Map.entry('5', "⁵"), Map.entry('6', "⁶"), Map.entry('7', "⁷"),
            Map.entry('8', "⁸"), Map.entry('9', "⁹"), Map.entry('+', "⁺"), Map.entry('-', "⁻"),
            Map.entry('n', "ⁿ"), Map.entry('i', "ⁱ"), Map.entry('(', "⁽"), Map.entry(')', "⁾")
    );

    private static final Map<Character, String> UNICODE_SUBSCRIPTS = Map.ofEntries(
            Map.entry('0', "₀"), Map.entry('1', "₁"), Map.entry('2', "₂"), Map.entry('3', "₃"),
            Map.entry('4', "₄"), Map.entry('5', "₅"), Map.entry('6', "₆"), Map.entry('7', "₇"),
            Map.entry('8', "₈"), Map.entry('9', "₉"), Map.entry('+', "₊"), Map.entry('-', "₋"),
            Map.entry('i', "ᵢ"), Map.entry('j', "ⱼ"), Map.entry('n', "ₙ"), Map.entry('x', "ₓ"),
            Map.entry('=', "₌"), Map.entry('(', "₍"), Map.entry(')', "₎")
    );

    private static final Set<String> UNARY_PREDECESSORS = Set.of(
            "加", "减", "乘以", "除以", "等于", "不等于", "小于", "大于", "小于等于", "大于等于",
            "推出", "趋近于", "(", "括号", "，", ","
    );

    private LatexMathParser() {
    }

    private record Slice(String content, int next) {
    }

    // ------------------------------------------------------------------------
    // 1. 中文语音语义输出（供 SpeechTextNormalizer / TTS / 浏览器朗读）
    // ------------------------------------------------------------------------
    public static String toSpokenChinese(String expr) {
        if (expr == null || expr.isBlank()) {
            return "";
        }
        String src = expr.trim();
        List<String> pieces = new ArrayList<>();
        int i = 0;

        while (i < src.length()) {
            char ch = src.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == '\\') {
                Slice cmdSlice = readCommand(src, i);
                String cmd = cmdSlice.content();
                i = cmdSlice.next();

                if ("left".equals(cmd) || "right".equals(cmd)) {
                    i = skipWs(src, i);
                    if (i < src.length() && src.charAt(i) == '.') {
                        i++;
                        continue;
                    }
                    if ("left".equals(cmd) && i < src.length() && src.charAt(i) == '|') {
                        int endBar = findMatchingAbs(src, i);
                        if (endBar > i) {
                            String inner = src.substring(i + 1, endBar).replaceAll("\\\\right\\s*$", "");
                            pieces.add(toSpokenChinese(inner) + "的绝对值");
                            i = endBar + 1;
                            continue;
                        }
                    }
                    continue;
                }
                if (LAYOUT_CMDS.contains(cmd)) {
                    continue;
                }
                if ("frac".equals(cmd) || "dfrac".equals(cmd) || "tfrac".equals(cmd)) {
                    Slice num = readBalancedGroup(src, i);
                    Slice den = readBalancedGroup(src, num.next());
                    i = den.next();
                    pieces.add(formatFractionSpeech(toSpokenChinese(num.content()), toSpokenChinese(den.content())));
                    continue;
                }
                if ("sqrt".equals(cmd)) {
                    Slice opt = readOptionalBracket(src, i);
                    Slice body = readBalancedGroup(src, opt.next());
                    i = body.next();
                    String spokenBody = toSpokenChinese(body.content());
                    String prefix = opt.content() != null ? toSpokenChinese(opt.content()) + "次根号" : "根号";
                    pieces.add(isSimpleAtom(body.content()) ? prefix + spokenBody : prefix + "下" + spokenBody);
                    continue;
                }
                if ("sum".equals(cmd) || "prod".equals(cmd) || "int".equals(cmd)) {
                    String opName = "sum".equals(cmd) ? "求和" : ("prod".equals(cmd) ? "连乘" : "积分");
                    String lower = null;
                    String upper = null;
                    for (int k = 0; k < 2; k++) {
                        i = skipWs(src, i);
                        if (i < src.length() && src.charAt(i) == '_') {
                            Slice arg = readBalancedGroup(src, i + 1);
                            lower = toSpokenChinese(arg.content());
                            i = arg.next();
                        } else if (i < src.length() && src.charAt(i) == '^') {
                            Slice arg = readBalancedGroup(src, i + 1);
                            upper = toSpokenChinese(arg.content());
                            i = arg.next();
                        }
                    }
                    if (lower != null && upper != null) {
                        pieces.add("从" + lower + "到" + upper + opName);
                    } else if (lower != null) {
                        pieces.add("对" + lower + opName);
                    } else {
                        pieces.add(opName);
                    }
                    continue;
                }
                if (TEXT_CMDS.contains(cmd)) {
                    Slice arg = readBalancedGroup(src, i);
                    i = arg.next();
                    pieces.add(arg.content().trim());
                    continue;
                }
                if ("%".equals(cmd)) {
                    String prev = pieces.isEmpty() ? "" : pieces.remove(pieces.size() - 1);
                    pieces.add("百分之" + prev);
                    continue;
                }
                if (SPEECH_CMD_MAP.containsKey(cmd)) {
                    String mapped = SPEECH_CMD_MAP.get(cmd);
                    if (!mapped.isEmpty()) {
                        pieces.add(mapped);
                    }
                    continue;
                }
                if (!cmd.isEmpty()) {
                    pieces.add(cmd);
                }
                continue;
            }

            if (ch == '(') {
                int close = findMatchingParen(src, i);
                if (close > i) {
                    String innerSpoken = toSpokenChinese(src.substring(i + 1, close));
                    i = skipWs(src, close + 1);
                    if (i < src.length() && src.charAt(i) == '^') {
                        Slice exp = readBalancedGroup(src, i + 1);
                        i = exp.next();
                        pieces.add(formatPowerSpeech("括号" + innerSpoken, toSpokenChinese(exp.content())));
                    } else {
                        pieces.add(innerSpoken);
                    }
                    continue;
                }
                i++;
                continue;
            }
            if (ch == ')') {
                i++;
                continue;
            }
            if (ch == '{') {
                Slice grp = readBalancedGroup(src, i);
                i = grp.next();
                String spoken = toSpokenChinese(grp.content());
                if (!spoken.isEmpty()) {
                    pieces.add(spoken);
                }
                continue;
            }
            if (ch == '}') {
                i++;
                continue;
            }
            if (ch == '|') {
                int close = findMatchingAbs(src, i);
                if (close > i) {
                    pieces.add(toSpokenChinese(src.substring(i + 1, close)) + "的绝对值");
                    i = close + 1;
                    continue;
                }
                i++;
                continue;
            }
            if (ch == '^') {
                Slice exp = readBalancedGroup(src, i + 1);
                i = exp.next();
                String base = pieces.isEmpty() ? "" : pieces.remove(pieces.size() - 1);
                pieces.add(formatPowerSpeech(base, toSpokenChinese(exp.content())));
                continue;
            }
            if (ch == '_') {
                Slice sub = readBalancedGroup(src, i + 1);
                i = sub.next();
                String base = pieces.isEmpty() ? "" : pieces.remove(pieces.size() - 1);
                pieces.add(base + "下标" + toSpokenChinese(sub.content()));
                continue;
            }

            // Multi-char operators first
            if (i + 1 < src.length()) {
                String two = src.substring(i, i + 2);
                switch (two) {
                    case "!=" -> { pieces.add("不等于"); i += 2; continue; }
                    case "<=" -> { pieces.add("小于等于"); i += 2; continue; }
                    case ">=" -> { pieces.add("大于等于"); i += 2; continue; }
                    case "->", "=>" -> { pieces.add("推出"); i += 2; continue; }
                    case "==" -> { pieces.add("等于"); i += 2; continue; }
                    default -> {}
                }
            }

            if (ch == '%') {
                String prev = pieces.isEmpty() ? "" : pieces.remove(pieces.size() - 1);
                pieces.add("百分之" + prev);
                i++;
                continue;
            }
            if (Character.isDigit(ch)) {
                int j = i;
                while (j < src.length() && (Character.isDigit(src.charAt(j)) || src.charAt(j) == '.')) {
                    j++;
                }
                pieces.add(src.substring(i, j));
                i = j;
                continue;
            }
            switch (ch) {
                case '+' -> { pieces.add("加"); i++; continue; }
                case '-' -> {
                    boolean unary = pieces.isEmpty() || UNARY_PREDECESSORS.contains(pieces.get(pieces.size() - 1));
                    pieces.add(unary ? "负" : "减");
                    i++;
                    continue;
                }
                case '=' -> { pieces.add("等于"); i++; continue; }
                case '<' -> { pieces.add("小于"); i++; continue; }
                case '>' -> { pieces.add("大于"); i++; continue; }
                case '×', '*' -> { pieces.add("乘以"); i++; continue; }
                case '÷' -> { pieces.add("除以"); i++; continue; }
                case '≤' -> { pieces.add("小于等于"); i++; continue; }
                case '≥' -> { pieces.add("大于等于"); i++; continue; }
                case '≠' -> { pieces.add("不等于"); i++; continue; }
                case '≈' -> { pieces.add("约等于"); i++; continue; }
                case '→', '⇒' -> { pieces.add("推出"); i++; continue; }
                default -> { pieces.add(String.valueOf(ch)); i++; }
            }
        }
        return String.join("", pieces).replaceAll("\\s+", "");
    }

    // ------------------------------------------------------------------------
    // 2. DOCX / PPTX 可读 Unicode 数学排版输出
    // ------------------------------------------------------------------------
    public static String toReadableUnicode(String expr) {
        if (expr == null || expr.isBlank()) {
            return "";
        }
        String src = expr.trim();
        StringBuilder out = new StringBuilder();
        int i = 0;

        while (i < src.length()) {
            char ch = src.charAt(i);
            if (Character.isWhitespace(ch)) {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != ' ') {
                    out.append(' ');
                }
                i++;
                continue;
            }
            if (ch == '\\') {
                Slice cmdSlice = readCommand(src, i);
                String cmd = cmdSlice.content();
                i = cmdSlice.next();

                if ("left".equals(cmd) || "right".equals(cmd)) {
                    i = skipWs(src, i);
                    if (i < src.length() && src.charAt(i) == '.') {
                        i++;
                    }
                    continue;
                }
                if (LAYOUT_CMDS.contains(cmd)) {
                    continue;
                }
                if ("frac".equals(cmd) || "dfrac".equals(cmd) || "tfrac".equals(cmd)) {
                    Slice num = readBalancedGroup(src, i);
                    Slice den = readBalancedGroup(src, num.next());
                    i = den.next();
                    String n = toReadableUnicode(num.content());
                    String d = toReadableUnicode(den.content());
                    out.append(wrapFractionPart(n)).append('/').append(wrapFractionPart(d));
                    continue;
                }
                if ("sqrt".equals(cmd)) {
                    Slice opt = readOptionalBracket(src, i);
                    Slice body = readBalancedGroup(src, opt.next());
                    i = body.next();
                    String inner = toReadableUnicode(body.content());
                    if (opt.content() != null) {
                        out.append(toUnicodeSuperscript(toReadableUnicode(opt.content())));
                    }
                    out.append('√').append(isSimpleAtom(body.content()) ? inner : "(" + inner + ")");
                    continue;
                }
                if (TEXT_CMDS.contains(cmd)) {
                    Slice arg = readBalancedGroup(src, i);
                    i = arg.next();
                    out.append(arg.content().trim());
                    continue;
                }
                if (UNICODE_CMD_MAP.containsKey(cmd)) {
                    String mapped = UNICODE_CMD_MAP.get(cmd);
                    boolean needsSpaces = Set.of("rightarrow", "to", "Rightarrow", "leftarrow", "Leftarrow",
                            "leftrightarrow", "Leftrightarrow", "leq", "le", "geq", "ge", "neq", "ne",
                            "approx", "equiv", "in", "notin", "subset", "subseteq", "cup", "cap").contains(cmd);
                    if (needsSpaces && !out.isEmpty() && out.charAt(out.length() - 1) != ' ') {
                        out.append(' ');
                    }
                    out.append(mapped);
                    if (needsSpaces) {
                        out.append(' ');
                    }
                    continue;
                }
                out.append(cmd);
                continue;
            }
            if (ch == '{') {
                Slice grp = readBalancedGroup(src, i);
                i = grp.next();
                out.append(toReadableUnicode(grp.content()));
                continue;
            }
            if (ch == '}') {
                i++;
                continue;
            }
            if (ch == '^') {
                Slice exp = readBalancedGroup(src, i + 1);
                i = exp.next();
                out.append(toUnicodeSuperscript(toReadableUnicode(exp.content())));
                continue;
            }
            if (ch == '_') {
                Slice sub = readBalancedGroup(src, i + 1);
                i = sub.next();
                out.append(toUnicodeSubscript(toReadableUnicode(sub.content())));
                continue;
            }
            if (i + 1 < src.length()) {
                String two = src.substring(i, i + 2);
                switch (two) {
                    case "!=" -> { out.append(" ≠ "); i += 2; continue; }
                    case "<=" -> { out.append(" ≤ "); i += 2; continue; }
                    case ">=" -> { out.append(" ≥ "); i += 2; continue; }
                    case "->" -> { out.append(" → "); i += 2; continue; }
                    case "=>" -> { out.append(" ⇒ "); i += 2; continue; }
                    default -> {}
                }
            }
            out.append(ch);
            i++;
        }
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------------
    // 3. 离线安全 HTML 数学排版输出（所有文本节点严格 HTML 转义）
    // ------------------------------------------------------------------------
    public static String toHtml(String expr) {
        if (expr == null || expr.isBlank()) {
            return "";
        }
        String src = expr.trim();
        StringBuilder out = new StringBuilder();
        int i = 0;

        while (i < src.length()) {
            char ch = src.charAt(i);
            if (Character.isWhitespace(ch)) {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != ' ') {
                    out.append(' ');
                }
                i++;
                continue;
            }
            if (ch == '\\') {
                Slice cmdSlice = readCommand(src, i);
                String cmd = cmdSlice.content();
                i = cmdSlice.next();

                if ("left".equals(cmd) || "right".equals(cmd)) {
                    i = skipWs(src, i);
                    if (i < src.length() && src.charAt(i) == '.') {
                        i++;
                    }
                    continue;
                }
                if (LAYOUT_CMDS.contains(cmd)) {
                    continue;
                }
                if ("frac".equals(cmd) || "dfrac".equals(cmd) || "tfrac".equals(cmd)) {
                    Slice num = readBalancedGroup(src, i);
                    Slice den = readBalancedGroup(src, num.next());
                    i = den.next();
                    out.append("<span class=\"math-frac\"><span class=\"math-num\">")
                            .append(toHtml(num.content()))
                            .append("</span><span class=\"math-den\">")
                            .append(toHtml(den.content()))
                            .append("</span></span>");
                    continue;
                }
                if ("sqrt".equals(cmd)) {
                    Slice opt = readOptionalBracket(src, i);
                    Slice body = readBalancedGroup(src, opt.next());
                    i = body.next();
                    if (opt.content() != null) {
                        out.append("<sup>").append(toHtml(opt.content())).append("</sup>");
                    }
                    out.append("√<span class=\"math-radicand\">").append(toHtml(body.content())).append("</span>");
                    continue;
                }
                if (TEXT_CMDS.contains(cmd)) {
                    Slice arg = readBalancedGroup(src, i);
                    i = arg.next();
                    out.append(escapeHtml(arg.content().trim()));
                    continue;
                }
                if (UNICODE_CMD_MAP.containsKey(cmd)) {
                    String mapped = UNICODE_CMD_MAP.get(cmd);
                    boolean needsSpaces = Set.of("rightarrow", "to", "Rightarrow", "leftarrow", "Leftarrow",
                            "leftrightarrow", "Leftrightarrow", "leq", "le", "geq", "ge", "neq", "ne",
                            "approx", "equiv", "in", "notin", "subset", "subseteq", "cup", "cap").contains(cmd);
                    if (needsSpaces && !out.isEmpty() && out.charAt(out.length() - 1) != ' ') {
                        out.append(' ');
                    }
                    out.append(escapeHtml(mapped));
                    if (needsSpaces) {
                        out.append(' ');
                    }
                    continue;
                }
                out.append(escapeHtml(cmd));
                continue;
            }
            if (ch == '{') {
                Slice grp = readBalancedGroup(src, i);
                i = grp.next();
                out.append(toHtml(grp.content()));
                continue;
            }
            if (ch == '}') {
                i++;
                continue;
            }
            if (ch == '^') {
                Slice exp = readBalancedGroup(src, i + 1);
                i = exp.next();
                out.append("<sup>").append(toHtml(exp.content())).append("</sup>");
                continue;
            }
            if (ch == '_') {
                Slice sub = readBalancedGroup(src, i + 1);
                i = sub.next();
                out.append("<sub>").append(toHtml(sub.content())).append("</sub>");
                continue;
            }
            if (i + 1 < src.length()) {
                String two = src.substring(i, i + 2);
                switch (two) {
                    case "!=" -> { out.append(" ≠ "); i += 2; continue; }
                    case "<=" -> { out.append(" ≤ "); i += 2; continue; }
                    case ">=" -> { out.append(" ≥ "); i += 2; continue; }
                    case "->" -> { out.append(" → "); i += 2; continue; }
                    case "=>" -> { out.append(" ⇒ "); i += 2; continue; }
                    default -> {}
                }
            }
            out.append(escapeHtml(String.valueOf(ch)));
            i++;
        }
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------------
    // Shared parsing helpers
    // ------------------------------------------------------------------------
    public static String formatFractionSpeech(String numerator, String denominator) {
        String num = SMALL_CN_NUM.getOrDefault(numerator.trim(), numerator.trim());
        String den = SMALL_CN_NUM.getOrDefault(denominator.trim(), denominator.trim());
        return den + "分之" + num;
    }

    private static String formatPowerSpeech(String base, String exp) {
        String e = exp.trim();
        if ("2".equals(e) || "二".equals(e)) {
            return base + "的平方";
        }
        if ("3".equals(e) || "三".equals(e)) {
            return base + "的立方";
        }
        if ("度".equals(e)) {
            return base + "度";
        }
        return base + "的" + e + "次方";
    }

    private static boolean isSimpleAtom(String raw) {
        if (raw == null) {
            return false;
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return false;
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean ok = Character.isLetterOrDigit(c) || (c >= '\u4e00' && c <= '\u9fa5');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String wrapFractionPart(String rendered) {
        if (rendered.contains(" ") || rendered.contains("+") || rendered.contains("-") || rendered.contains("/")) {
            return "(" + rendered + ")";
        }
        return rendered;
    }

    private static String toUnicodeSuperscript(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            String mapped = UNICODE_SUPERSCRIPTS.get(text.charAt(i));
            if (mapped == null) {
                return "^(" + text + ")";
            }
            sb.append(mapped);
        }
        return sb.toString();
    }

    private static String toUnicodeSubscript(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            String mapped = UNICODE_SUBSCRIPTS.get(text.charAt(i));
            if (mapped == null) {
                return text.length() > 1 ? "_(" + text + ")" : "_" + text;
            }
            sb.append(mapped);
        }
        return sb.toString();
    }

    private static int skipWs(String src, int i) {
        while (i < src.length() && Character.isWhitespace(src.charAt(i))) {
            i++;
        }
        return i;
    }

    private static Slice readCommand(String src, int backslashIdx) {
        int j = backslashIdx + 1;
        if (j >= src.length()) {
            return new Slice("", j);
        }
        if (Character.isLetter(src.charAt(j))) {
            while (j < src.length() && Character.isLetter(src.charAt(j))) {
                j++;
            }
            return new Slice(src.substring(backslashIdx + 1, j), j);
        }
        return new Slice(String.valueOf(src.charAt(j)), j + 1);
    }

    private static Slice readBalancedGroup(String src, int idx) {
        int i = skipWs(src, idx);
        if (i >= src.length()) {
            return new Slice("", i);
        }
        if (src.charAt(i) == '{') {
            int depth = 0;
            int start = i + 1;
            for (int j = i; j < src.length(); j++) {
                if (src.charAt(j) == '\\' && j + 1 < src.length()) {
                    j++;
                    continue;
                }
                if (src.charAt(j) == '{') {
                    depth++;
                } else if (src.charAt(j) == '}') {
                    depth--;
                    if (depth == 0) {
                        return new Slice(src.substring(start, j), j + 1);
                    }
                }
            }
            return new Slice(src.substring(start), src.length());
        }
        if (src.charAt(i) == '\\') {
            Slice cmd = readCommand(src, i);
            return new Slice(src.substring(i, cmd.next()), cmd.next());
        }
        return new Slice(String.valueOf(src.charAt(i)), i + 1);
    }

    private static Slice readOptionalBracket(String src, int idx) {
        int i = skipWs(src, idx);
        if (i >= src.length() || src.charAt(i) != '[') {
            return new Slice(null, idx);
        }
        int depth = 0;
        int start = i + 1;
        for (int j = i; j < src.length(); j++) {
            if (src.charAt(j) == '[') {
                depth++;
            } else if (src.charAt(j) == ']') {
                depth--;
                if (depth == 0) {
                    return new Slice(src.substring(start, j), j + 1);
                }
            }
        }
        return new Slice(null, idx);
    }

    private static int findMatchingParen(String src, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < src.length(); i++) {
            if (src.charAt(i) == '\\' && i + 1 < src.length()) {
                i++;
                continue;
            }
            if (src.charAt(i) == '(') {
                depth++;
            } else if (src.charAt(i) == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findMatchingAbs(String src, int openIdx) {
        int braceDepth = 0;
        for (int i = openIdx + 1; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                braceDepth++;
            } else if (c == '}') {
                braceDepth = Math.max(0, braceDepth - 1);
            } else if (c == '|' && braceDepth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String escapeHtml(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
