package com.teacherai.block5.runtime;

import com.teacherai.contract.sandbox.CodePreflightResultDTO;
import com.teacherai.contract.sandbox.CodePreflightService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 区块 5 真实 Python 沙箱 AST 兼容性预检服务：供区块 3 生成校验与区块 4 质量门禁通过 common-contract 调用。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "false")
public class PythonSandboxPreflightService implements CodePreflightService {

    private final String python;
    private final ObjectMapper objectMapper;

    public PythonSandboxPreflightService(@Value("${app.sandbox.python:python}") String python,
                                         ObjectMapper objectMapper) {
        this.python = python;
        this.objectMapper = objectMapper;
    }

    @Override
    public CodePreflightResultDTO preflight(String language, String sourceCode) {
        if (language != null && !language.isBlank() && !"python".equalsIgnoreCase(language.trim())) {
            return CodePreflightResultDTO.fail("UNSUPPORTED_LANGUAGE", null,
                    "当前沙箱仅支持 Python 教学代码（收到语言：" + language + "）");
        }
        return PythonWorker.preflight(python, objectMapper, sourceCode);
    }
}
