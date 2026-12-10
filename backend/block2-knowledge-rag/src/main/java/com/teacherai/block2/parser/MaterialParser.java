package com.teacherai.block2.parser;

import java.nio.file.Path;
import java.util.Set;

/**
 * 多格式解析策略接口（策略模式）。
 *
 * <p>新增一种资料格式只需新增一个实现并声明它支持的扩展名，
 * {@link MaterialParserRegistry} 会自动完成注册与分流，Worker 代码零改动（开闭原则）。</p>
 */
public interface MaterialParser {

    /** 本解析器负责的扩展名集合（全小写、不含点）。 */
    Set<String> supportedExtensions();

    /**
     * 解析单个文件。
     *
     * <p>实现约定：必须使用 try-with-resources 关闭全部流/文档对象，避免 Windows 下
     * 文件句柄泄漏导致原件无法删除；解析失败抛 {@link MaterialParseException}。</p>
     *
     * @param file      原件绝对路径
     * @param extension 小写扩展名
     */
    ParsedDocument parse(Path file, String extension);
}
