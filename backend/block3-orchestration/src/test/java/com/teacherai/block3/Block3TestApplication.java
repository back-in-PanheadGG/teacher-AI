package com.teacherai.block3;

import com.teacherai.block3.support.Block3TestConfiguration;
import com.teacherai.block3.support.Block3TestExceptionHandler;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

/**
 * 区块 3 独立测试上下文：只加载本模块真实实现与 common-contract 的外部接口桩。
 */
@SpringBootApplication
@Import({Block3TestConfiguration.class, Block3TestExceptionHandler.class})
public class Block3TestApplication {
}
