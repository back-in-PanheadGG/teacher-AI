package com.teacherai.block1.system;

import com.teacherai.block1.ai.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 启动配置自检器：
 * <ul>
 *     <li>在 {@code prod}/{@code production} Profile 下严格阻断所有 Mock 开关、演示种子、内存库、缺失模型凭据、不可信演示身份模式及弱/缺失认证密钥；</li>
 *     <li>通过 {@link SmartInitializingSingleton} 在内嵌 Tomcat 开始监听端口之前完成关键配置校验，避免非法正式配置在拒启前短暂暴露端口；</li>
 *     <li>按真实生效开关与数据源元信息输出准确摘要，明确区分“凭据已配置”与“外部模型实际连通性”，严禁输出密钥内容。</li>
 * </ul>
 */
@Component
public class StartupConfigValidator implements SmartInitializingSingleton, ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupConfigValidator.class);
    private static final int MIN_SECRET_LENGTH = 16;
    private static final Set<String> PLACEHOLDER_MARKERS = Set.of(
            "replace-with", "your-deepseek", "your-key", "changeme", "change-me",
            "example", "placeholder", "sk-your-", "demo-secret"
    );

    private final Environment environment;
    private final AiProperties aiProperties;
    private final InfraProperties infraProperties;
    private final MockFlagsProperties mockFlags;
    private final ObjectProvider<DataSource> dataSourceProvider;
    private final AtomicBoolean validated = new AtomicBoolean(false);

    public StartupConfigValidator(Environment environment,
                                  AiProperties aiProperties,
                                  InfraProperties infraProperties,
                                  MockFlagsProperties mockFlags) {
        this(environment, aiProperties, infraProperties, mockFlags, null);
    }

    @Autowired
    public StartupConfigValidator(Environment environment,
                                  AiProperties aiProperties,
                                  InfraProperties infraProperties,
                                  MockFlagsProperties mockFlags,
                                  ObjectProvider<DataSource> dataSourceProvider) {
        this.environment = environment;
        this.aiProperties = aiProperties;
        this.infraProperties = infraProperties;
        this.mockFlags = mockFlags;
        this.dataSourceProvider = dataSourceProvider;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validateAndReport();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!validated.get()) {
            validateAndReport();
        }
    }

    void validateAndReport() {
        boolean prod = environment.acceptsProfiles(Profiles.of("prod", "production"));
        DatasourceSummary ds = inspectDatasource();
        String authMode = normalizeAuthMode(infraProperties.getAuthMode());
        boolean aiKeyConfigured = isConfiguredRealSecret(aiProperties.getApiKey(), 8);

        List<String> prodViolations = new ArrayList<>();
        if (aiProperties.isMock() || mockFlags.isBlock1Ai()) {
            prodViolations.add("app.ai.mock 与 teacherai.mock.block1-ai 在正式环境必须为 false");
        }
        if (mockFlags.isBlock2Rag() || mockFlags.isBlock3Chat()
                || mockFlags.isBlock4Lesson() || mockFlags.isBlock5Runtime()) {
            prodViolations.add("teacherai.mock.block2-rag / block3-chat / block4-lesson / block5-runtime 在正式环境必须全部为 false");
        }
        if (mockFlags.isBlock4Code()) {
            prodViolations.add("预留开关 teacherai.mock.block4-code 在正式环境必须为 false");
        }
        if (!aiProperties.isMock() && !aiKeyConfigured) {
            prodViolations.add("未配置有效的 AI_API_KEY（app.ai.api-key 不能为空或使用示例占位符）");
        }
        if (infraProperties.isSeedDemoProject()) {
            prodViolations.add("正式环境禁止初始化演示项目（app.infra.seed-demo-project 必须为 false）");
        }
        if (!infraProperties.isRequireAuthHeader()) {
            prodViolations.add("正式环境必须开启强制身份认证（app.infra.require-auth-header=true）");
        }
        if (infraProperties.isAllowDemoFallback() || "demo".equals(authMode)) {
            prodViolations.add("正式环境禁止使用演示身份模式或默认演示身份回退（需设置 app.infra.auth-mode=signed 或 trusted-gateway，且 app.infra.allow-demo-fallback=false）");
        }
        if ("signed".equals(authMode)) {
            String signingSecret = infraProperties.effectiveSigningSecret();
            if (!isConfiguredRealSecret(signingSecret, MIN_SECRET_LENGTH)) {
                prodViolations.add("正式环境 signed 认证模式必须配置至少 16 位强密钥（AUTH_SIGNING_SECRET 或 FANYA_SIGNING_SECRET）");
            }
        } else if ("trusted-gateway".equals(authMode)) {
            if (!isConfiguredRealSecret(infraProperties.getTrustedGatewaySecret(), MIN_SECRET_LENGTH)) {
                prodViolations.add("正式环境 trusted-gateway 模式必须配置至少 16 位网关共享密钥（TRUSTED_GATEWAY_SECRET）");
            }
        } else if (!"demo".equals(authMode)) {
            prodViolations.add("不支持的 app.infra.auth-mode 值: " + authMode + "（允许值：signed、trusted-gateway）");
        }

        if (ds.inMemory() || ds.urlBlank()) {
            prodViolations.add("正式环境禁止使用内存或空数据源（当前识别类型=" + ds.engineType() + "，请配置持久化 MySQL 8.0 或外部持久化数据源）");
        }

        if (prod && !prodViolations.isEmpty()) {
            String message = "正式环境启动配置校验未通过，已拒绝启动:\n - " + String.join("\n - ", prodViolations);
            log.error(message);
            throw new IllegalStateException(message);
        }

        String profiles = String.join(",", environment.getActiveProfiles());
        if (!prod) {
            log.info("Teacher-AI 启动自检完成: profiles=[{}], dbType={}, persistentDb={}, aiMock={}, aiCredentialsConfigured={}, aiConnectivityVerified=false(未在启动时探测外部模型), activeMocks=[b1={},b2={},b3={},b4={},b5={}], reservedFlags=[b4Code={}], authMode={}, requireAuthHeader={}, allowDemoFallback={}",
                    profiles,
                    ds.engineType(),
                    !ds.inMemory() && !ds.urlBlank(),
                    aiProperties.isMock(),
                    aiKeyConfigured,
                    mockFlags.isBlock1Ai(),
                    mockFlags.isBlock2Rag(),
                    mockFlags.isBlock3Chat(),
                    mockFlags.isBlock4Lesson(),
                    mockFlags.isBlock5Runtime(),
                    mockFlags.isBlock4Code(),
                    authMode,
                    infraProperties.isRequireAuthHeader(),
                    infraProperties.isAllowDemoFallback());
        } else {
            log.info("Teacher-AI 正式环境静态配置自检通过: profiles=[{}], dbType={}, persistentDb=true, allMocks=false(reserved b4Code=false), aiCredentialsConfigured=true, aiConnectivityVerified=false(仅校验凭据已配置，不代表外部模型已连通), authMode={}, requireAuthHeader=true, allowDemoFallback=false",
                    profiles,
                    ds.engineType(),
                    authMode);
        }
        validated.set(true);
    }

    DatasourceSummary inspectDatasource() {
        String configuredUrl = environment.getProperty("spring.datasource.url", "");
        String product = "";
        String liveUrl = configuredUrl;
        if (dataSourceProvider != null) {
            DataSource ds = dataSourceProvider.getIfAvailable();
            if (ds != null) {
                try (Connection conn = ds.getConnection()) {
                    DatabaseMetaData meta = conn.getMetaData();
                    if (meta.getDatabaseProductName() != null) {
                        product = meta.getDatabaseProductName();
                    }
                    if (meta.getURL() != null && !meta.getURL().isBlank()) {
                        liveUrl = meta.getURL();
                    }
                } catch (Exception ex) {
                    log.debug("启动自检读取数据源元信息失败，回退至配置 URL 判定: {}", ex.getClass().getSimpleName());
                }
            }
        }
        String lowerUrl = liveUrl == null ? "" : liveUrl.trim().toLowerCase(Locale.ROOT);
        boolean urlBlank = lowerUrl.isBlank();
        boolean inMemory = lowerUrl.contains(":mem:") || lowerUrl.contains("jdbc:hsqldb:mem")
                || lowerUrl.contains("jdbc:derby:memory");
        String engineType;
        if (urlBlank) {
            engineType = "unconfigured";
        } else if (lowerUrl.startsWith("jdbc:mysql:")) {
            engineType = product.isBlank() ? "mysql" : product.toLowerCase(Locale.ROOT);
        } else if (lowerUrl.startsWith("jdbc:mariadb:")) {
            engineType = "mariadb";
        } else if (lowerUrl.startsWith("jdbc:postgresql:")) {
            engineType = "postgresql";
        } else if (lowerUrl.startsWith("jdbc:h2:mem:")) {
            engineType = "h2-memory";
        } else if (lowerUrl.startsWith("jdbc:h2:file:") || lowerUrl.startsWith("jdbc:h2:")) {
            engineType = inMemory ? "h2-memory" : "h2-file";
        } else if (!product.isBlank()) {
            engineType = product.toLowerCase(Locale.ROOT);
        } else {
            engineType = "unknown-jdbc";
        }
        return new DatasourceSummary(engineType, inMemory, urlBlank);
    }

    private static String normalizeAuthMode(String mode) {
        return (mode == null || mode.isBlank()) ? "demo" : mode.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isPlaceholderSecret(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        for (String marker : PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isConfiguredRealSecret(String value, int minLength) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.length() < minLength) {
            return false;
        }
        return !isPlaceholderSecret(trimmed);
    }

    record DatasourceSummary(String engineType, boolean inMemory, boolean urlBlank) {
    }
}
