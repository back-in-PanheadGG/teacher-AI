package com.teacherai.block2.parser;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 解析器注册表（策略模式的“上下文”）：按扩展名把文件路由到具体 {@link MaterialParser}。
 *
 * <p>Spring 会把容器里所有 {@code MaterialParser} 实现注入到 {@code List} 中，
 * 这里在构造期建立 “扩展名 → 解析器” 的索引，运行时 O(1) 查表。
 * 新增格式只需新增一个 {@code @Component} 实现类，注册表与 Worker 均无需修改。</p>
 */
@Component
public class MaterialParserRegistry {

    private final Map<String, MaterialParser> parsersByExtension;
    private final List<MaterialParser> parsers;

    public MaterialParserRegistry(List<MaterialParser> parsers) {
        this.parsers = List.copyOf(parsers);
        Map<String, MaterialParser> index = new LinkedHashMap<>();
        for (MaterialParser parser : this.parsers) {
            for (String extension : parser.supportedExtensions()) {
                MaterialParser previous = index.put(extension.toLowerCase(Locale.ROOT), parser);
                if (previous != null) {
                    throw new IllegalStateException("扩展名 ." + extension + " 被多个解析器声明: "
                            + previous.getClass().getName() + " / " + parser.getClass().getName());
                }
            }
        }
        this.parsersByExtension = Map.copyOf(index);
    }

    /** 全部支持的扩展名（用于上传校验与错误提示）。 */
    public Set<String> supportedExtensions() {
        return parsersByExtension.keySet();
    }

    public boolean supports(String extension) {
        return extension != null && parsersByExtension.containsKey(extension.toLowerCase(Locale.ROOT));
    }

    public Optional<MaterialParser> find(String extension) {
        if (extension == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(parsersByExtension.get(extension.toLowerCase(Locale.ROOT)));
    }

    /**
     * 取解析器，找不到时抛出统一业务异常 40002（格式不支持），
     * 让 GlobalExceptionHandler 输出标准 ApiResponse。
     */
    public MaterialParser require(String extension) {
        return find(extension).orElseThrow(() -> new BusinessException(
                ErrorCode.UNSUPPORTED_FILE,
                "不支持的文件格式: " + (extension == null ? "(未知)" : "." + extension)
        ));
    }

    public int parserCount() {
        return parsers.size();
    }
}
