package com.teacherai.block2;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * 区块 2 集成测试专用启动类。
 *
 * <p>为什么不在 block2 的 main 里放启动类？因为整个系统只有 {@code app-bootstrap} 一个可执行入口
 * （团队红线：唯一启动入口）。这里放在 test 源码里，让 block2 能在“只依赖 common-contract 编译、
 * 区块 1 仅 test scope”的前提下独立跑通全链路集成测试，既不越界也能自测。</p>
 */
@SpringBootApplication(scanBasePackages = "com.teacherai")
@EnableJpaRepositories(basePackages = "com.teacherai")
@EntityScan(basePackages = "com.teacherai")
public class Block2TestApplication {
}
