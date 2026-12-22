package com.teacherai.contract.sandbox;

/**
 * 区块 5 暴露给区块 3/4 的只读代码沙箱兼容性预检契约接口。
 *
 * <p>在课程版本提交或局部修改落库前，校验教学代码与变体是否满足真实沙箱的语法与安全边界；
 * 不合格代码应返回具体规则与行号，供编排层定向修复后再提交版本。</p>
 */
public interface CodePreflightService {

    CodePreflightResultDTO preflight(String language, String sourceCode);
}
