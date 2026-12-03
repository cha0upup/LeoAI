package org.leo.ai.channel;

import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.leo.core.entity.AiModelCapability;
import org.leo.core.entity.AiModelConfig;
import org.leo.core.entity.AiProvider;
import org.leo.core.entity.AiProviderSummary;
import org.leo.core.entity.ProviderCapabilities;
import org.leo.dao.mapper.AiModelCapabilityMapper;
import org.leo.dao.mapper.AiModelConfigMapper;
import org.leo.dao.mapper.AiProviderMapper;
import org.leo.web.config.ApiResponseStatusAdvice;
import org.leo.web.controller.platform.admin.AiModelConfigController;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AiModelConfigurationIntegrationTest {
    private static final String DAMAGED_SECRET = "invalid-fixture-ciphertext";

    @TempDir Path temp;
    private AnnotationConfigApplicationContext context;
    private DataSource dataSource;
    private com.zaxxer.hikari.HikariDataSource pool;
    private JdbcTemplate jdbc;
    private AiModelConfigService configs;
    private DelegatingChatModel chat;
    private DataSourceTransactionManager transactions;

    @BeforeEach
    void setUp() throws Exception {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.enforceForeignKeys(true);
        sqlite.setBusyTimeout(5000);
        SQLiteDataSource ds = new SQLiteDataSource(sqlite);
        ds.setUrl("jdbc:sqlite:" + temp.resolve("models.db"));
        pool = new com.zaxxer.hikari.HikariDataSource();
        pool.setDataSource(ds);
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(1000);
        dataSource = pool;
        initializeSchema();
        jdbc = new JdbcTemplate(dataSource);
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        org.apache.ibatis.session.Configuration mybatis = new org.apache.ibatis.session.Configuration();
        mybatis.setMapUnderscoreToCamelCase(true);
        mybatis.addMapper(AiProviderMapper.class);
        mybatis.addMapper(AiModelConfigMapper.class);
        mybatis.addMapper(AiModelCapabilityMapper.class);
        factory.setConfiguration(mybatis);
        SqlSessionFactory sessionFactory = factory.getObject();
        SqlSessionTemplate template = new SqlSessionTemplate(sessionFactory);
        transactions = new DataSourceTransactionManager(dataSource);
        context = new AnnotationConfigApplicationContext();
        context.register(TxConfig.class);
        context.registerBean(DataSourceTransactionManager.class, () -> transactions);
        context.registerBean(AiProviderMapper.class, () -> template.getMapper(AiProviderMapper.class));
        context.registerBean(AiModelConfigMapper.class, () -> template.getMapper(AiModelConfigMapper.class));
        context.registerBean(AiModelCapabilityMapper.class, () -> template.getMapper(AiModelCapabilityMapper.class));
        context.registerBean(AiSecretCryptoService.class, () -> new AiSecretCryptoService("test-master", "unused"));
        context.register(AiModelConfigService.class, DynamicModelProvider.class,
                DelegatingChatModel.class);
        context.refresh();
        configs = context.getBean(AiModelConfigService.class);
        chat = context.getBean(DelegatingChatModel.class);
    }

    @AfterEach
    void tearDown() {
        if (context != null) context.close();
        if (pool != null) pool.close();
    }

    @Test
    void failedDefaultCreationRollsBackBothRowsAndRuntime() {
        AiProvider provider = provider("primary");
        AiModelConfig first = model(provider, "first");
        Object delegate = chat.getDelegate();
        assertNotNull(delegate);
        AiModelConfig conflicting = draft(provider, "first");
        conflicting.setIsActive(1);
        assertThrows(RuntimeException.class, () -> configs.create(conflicting));
        assertEquals(first.getId(), configs.getActive().getId());
        assertSame(delegate, chat.getDelegate());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_configs", Integer.class));
    }

    @Test
    void runtimeChangesOnlyAfterCommitAndDeletingTheDefaultClearsDelegates() {
        AiProvider provider = provider("primary");
        AiModelConfig first = model(provider, "first");
        AiProvider secondary = provider("secondary");
        AiModelConfig second = model(secondary, "second");
        jdbc.update("UPDATE ai_model_configs SET fallback_model_id=? WHERE id=?", second.getId(), first.getId());
        Object delegate = chat.getDelegate();
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            configs.activate(second.getId());
            assertSame(delegate, chat.getDelegate());
            status.setRollbackOnly();
        });
        assertEquals(first.getId(), configs.getActive().getId());
        assertSame(delegate, chat.getDelegate());
        transaction.executeWithoutResult(status -> {
            configs.activate(second.getId());
            assertSame(delegate, chat.getDelegate());
        });
        assertNotSame(delegate, chat.getDelegate());
        assertEquals(second.getId(), configs.getActive().getId());
        damageStoredProviderSecrets(secondary.getId());
        assertTrue(configs.deleteById(second.getId()));
        assertFalse(configs.deleteById(second.getId()));
        assertNull(configs.findById(first.getId()).getFallbackModelId());
        assertNull(configs.getActive());
        assertNull(chat.getDelegate());
    }

    @Test
    void providerSummaryAndDeletionWorkWithoutDecryptingCredentials() {
        AiProvider removed = provider("removed");
        AiModelConfig active = model(removed, "active");
        AiModelConfig sibling = model(removed, "sibling");
        AiProvider kept = provider("kept");
        AiModelConfig retained = model(kept, "retained");
        jdbc.update("UPDATE ai_model_configs SET fallback_model_id=? WHERE id=?", active.getId(), retained.getId());
        configs.applyProbeResult(active, Map.of("streaming", true));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_capability_observations WHERE provider_id=?",
                Integer.class, removed.getId()));

        Object delegate = chat.getDelegate();
        jdbc.execute("CREATE TRIGGER preserve_provider BEFORE DELETE ON ai_providers BEGIN SELECT RAISE(IGNORE); END");
        assertFalse(configs.deleteProvider(removed.getId()));
        assertNotNull(configs.findById(active.getId()));
        assertEquals(active.getId(), configs.findById(retained.getId()).getFallbackModelId());
        assertSame(delegate, chat.getDelegate());
        jdbc.execute("DROP TRIGGER preserve_provider");

        damageStoredProviderSecrets(removed.getId());
        List<AiProviderSummary> summaries = configs.listProviderSummaries();
        assertEquals(List.of(removed.getId(), kept.getId()), summaries.stream().map(AiProviderSummary::id).toList());
        assertEquals("removed", summaries.get(0).name());
        assertTrue(summaries.get(0).headersConfigured());
        assertFalse(summaries.get(1).headersConfigured());
        assertTrue(summaries.stream().allMatch(AiProviderSummary::apiKeyConfigured));
        assertTrue(configs.deleteProvider(removed.getId()));
        assertFalse(configs.deleteProvider(removed.getId()));
        assertNull(configs.findProviderById(removed.getId()));
        assertNull(configs.findById(active.getId()));
        assertNull(configs.findById(sibling.getId()));
        assertNull(configs.findById(retained.getId()).getFallbackModelId());
        assertNotNull(configs.findProviderById(kept.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_capability_observations WHERE provider_id=?",
                Integer.class, removed.getId()));
        assertNull(chat.getDelegate());
    }

    @Test
    void providerChangeUsesOneStoredConnectionAndRefreshesRuntimeOnlyAfterCommit() {
        AiProvider provider = provider("primary");
        AiModelConfig first = model(provider, "first");
        AiModelConfig second = model(provider, "second");
        Object delegate = chat.getDelegate();
        assertNotNull(delegate);
        String oldModelTime = "2000-01-01 00:00:00";
        jdbc.update("UPDATE ai_model_configs SET update_time=? WHERE provider_id=?", oldModelTime, provider.getId());
        jdbc.execute("CREATE TRIGGER reject_model_write BEFORE UPDATE ON ai_model_configs "
                + "BEGIN SELECT RAISE(ABORT, 'provider update must not rewrite model settings'); END");
        AiProvider patch = new AiProvider();
        patch.setName("updated-provider");
        patch.setApiKey("replacement-key");
        patch.setHeadersJson("{\"X-Fixture\":\"replacement\"}");
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            assertEquals("test-key", configs.findById(first.getId()).getApiKey());
            configs.updateProvider(provider.getId(), patch);
            assertEquals("replacement-key", configs.findById(first.getId()).getApiKey());
            assertSame(delegate, chat.getDelegate());
            status.setRollbackOnly();
        });
        assertEquals("test-key", configs.findProviderById(provider.getId()).getApiKey());
        assertEquals("test-key", configs.findById(first.getId()).getApiKey());
        assertSame(delegate, chat.getDelegate());

        AiProvider updated = configs.updateProvider(provider.getId(), patch);
        var enabled = configs.listAvailableModels().stream()
                .map(AiModelConfigService.CatalogEntry::config).toList();
        assertEquals(Set.of(first.getId(), second.getId()),
                enabled.stream().map(AiModelConfig::getId).collect(Collectors.toSet()));
        for (AiModelConfig row : enabled) {
            assertEquals("updated-provider", row.getProviderName());
            assertEquals("replacement-key", row.getApiKey());
            assertEquals(updated.getHeadersJson(), row.getHeadersJson());
            assertEquals(updated.getUpdateTime(), row.getUpdateTime());
        }
        assertEquals(Set.of(first.getId(), second.getId()), Set.copyOf(configs.listModelIds()));
        assertEquals(oldModelTime, jdbc.queryForObject(
                "SELECT update_time FROM ai_model_configs WHERE id=?", String.class, first.getId()));
        assertNotNull(chat.getDelegate());
        assertNotSame(delegate, chat.getDelegate());
    }

    @Test
    void disablingProviderClearsItsDefaultAndEnabledModelsButKeepsOtherModels() {
        AiProvider primary = provider("primary");
        AiModelConfig active = model(primary, "active");
        AiModelConfig sibling = model(primary, "sibling");
        AiModelConfig unrelated = model(provider("unrelated"), "unrelated");
        AiProvider patch = new AiProvider();
        patch.setEnabled(0);

        configs.updateProvider(primary.getId(), patch);

        assertNull(configs.getActive());
        assertNull(chat.getDelegate());
        assertEquals(0, configs.findById(active.getId()).getIsActive());
        assertEquals(0, configs.findById(active.getId()).getEnabled());
        assertEquals(0, configs.findById(sibling.getId()).getEnabled());
        assertEquals(Set.of(unrelated.getId()), configs.listAvailableModels().stream()
                .map(entry -> entry.config().getId()).collect(Collectors.toSet()));
    }

    @Test
    void providerUpdateAndHealthLookupDoNotDependOnUnrelatedProviderCredentials() {
        AiProvider primary = provider("primary");
        AiModelConfig active = model(primary, "active");
        AiProvider unrelated = provider("unrelated");
        AiModelConfig unrelatedDraft = draft(unrelated, "unrelated");
        unrelatedDraft.setEnabled(0);
        AiModelConfig unrelatedModel = configs.create(unrelatedDraft).config();
        damageStoredProviderSecrets(unrelated.getId());

        assertEquals(List.of(active.getId(), unrelatedModel.getId()), configs.listModelIds());
        assertTrue(configs.modelExists(unrelatedModel.getId()));
        assertFalse(configs.modelExists(Integer.MAX_VALUE));

        AiProvider patch = new AiProvider();
        patch.setName("updated-provider");
        patch.setApiKey("replacement-key");
        patch.setHeadersJson("{\"X-Fixture\":\"replacement\"}");

        AiProvider updated = assertDoesNotThrow(() -> configs.updateProvider(primary.getId(), patch));

        AiModelConfig refreshed = configs.findById(active.getId());
        assertEquals("updated-provider", refreshed.getProviderName());
        assertEquals(updated.getApiKey(), refreshed.getApiKey());
        assertEquals(updated.getHeadersJson(), refreshed.getHeadersJson());
        AiSecretCryptoService crypto = context.getBean(AiSecretCryptoService.class);
        assertTrue(crypto.isEncrypted(jdbc.queryForObject(
                "SELECT api_key FROM ai_providers WHERE id=?", String.class, primary.getId())));
        assertTrue(crypto.isEncrypted(jdbc.queryForObject(
                "SELECT headers_json FROM ai_providers WHERE id=?", String.class, primary.getId())));
        assertEquals(Map.of("api_key", DAMAGED_SECRET, "headers_json", DAMAGED_SECRET), jdbc.queryForMap(
                "SELECT api_key, headers_json FROM ai_providers WHERE id=?", unrelated.getId()));
        assertNotNull(chat.getDelegate());
    }

    @Test
    void activatingAModelReturnsTheFallbackNameWithoutDecryptingItsCredentials() throws Exception {
        AiModelConfig previous = model(provider("previous"), "previous model");
        AiModelConfig primary = model(provider("primary"), "primary model");
        AiProvider fallbackProvider = provider("fallback");
        AiModelConfig fallback = model(fallbackProvider, "fallback display name");
        jdbc.update("UPDATE ai_model_configs SET fallback_model_id=? WHERE id=?", fallback.getId(), primary.getId());
        damageStoredProviderSecrets(fallbackProvider.getId());
        assertEquals(previous.getId(), configs.getActive().getId());

        var controller = new AiModelConfigController(configs, mock(AiModelConnectionTestService.class),
                mock(AiModelFailoverService.class),
                mock(AiModelCapabilityProbeService.class), mock(AiModelDiscoveryService.class));
        var response = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiResponseStatusAdvice()).build()
                .perform(post("/platform/admin/ai-models/{id}/activate", primary.getId()));

        assertEquals(primary.getId(), configs.getActive().getId());
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fallbackModelId").value(fallback.getId()))
                .andExpect(jsonPath("$.data.fallbackModelName").value(fallback.getName()));
    }

    @Test
    void modelWritesReturnTheSameCatalogFieldsAsTheList() {
        AiProvider primary = provider("primary");
        AiModelConfig fallback = model(provider("fallback"), "fallback name");
        String providerTime = "2099-01-01 00:00:00";
        jdbc.update("UPDATE ai_providers SET update_time=? WHERE id=?", providerTime, primary.getId());

        AiModelConfig draft = draft(primary, "primary model");
        draft.setFallbackModelId(fallback.getId());
        var created = configs.create(draft);
        assertNotNull(created.config().getId());
        assertEquals(fallback.getName(), created.fallbackModelName());
        assertEquals(providerTime, created.config().getUpdateTime());

        configs.applyProbeResult(created.config(), Map.of("structuredOutput", true));
        var patch = new AiModelConfig();
        patch.setName("renamed");
        patch.setFallbackModelId(fallback.getId());
        var updated = configs.update(created.config().getId(), patch);
        var active = configs.activate(created.config().getId());
        var listed = configs.listCatalog().stream()
                .filter(entry -> entry.config().getId().equals(created.config().getId()))
                .findFirst().orElseThrow();

        assertEquals("renamed", updated.config().getName());
        assertEquals(1, active.config().getIsActive());
        assertTrue(listed.capabilities().supportsStructuredOutput());
        for (var saved : List.of(updated, active)) {
            assertEquals(listed.capabilities(), saved.capabilities());
            assertEquals(listed.capabilityModelName(), saved.capabilityModelName());
            assertEquals(listed.fallbackModelName(), saved.fallbackModelName());
            assertEquals(listed.config().getUpdateTime(), saved.config().getUpdateTime());
        }
    }

    @Test
    void savingFallbackRejectsSelfReferencesNewCyclesAndExistingCycles() {
        AiProvider provider = provider("primary");
        AiModelConfig source = model(provider, "source");
        AiModelConfig middle = model(provider, "middle");
        AiModelConfig tail = model(provider, "tail");

        var self = assertThrows(IllegalArgumentException.class,
                () -> configs.update(tail.getId(), fallbackPatch(tail)));
        assertTrue(self.getMessage().contains("指向自身"));
        configs.update(middle.getId(), fallbackPatch(tail));
        configs.update(source.getId(), fallbackPatch(middle));

        var newCycle = assertThrows(IllegalArgumentException.class,
                () -> configs.update(tail.getId(), fallbackPatch(source)));
        assertTrue(newCycle.getMessage().contains("循环"));
        assertNull(configs.findById(tail.getId()).getFallbackModelId());

        jdbc.update("UPDATE ai_model_configs SET fallback_model_id=? WHERE id=?", middle.getId(), tail.getId());
        AiModelConfig draft = draft(provider, "new source");
        draft.setFallbackModelId(source.getId());
        var existingCycle = assertThrows(IllegalArgumentException.class, () -> configs.create(draft));
        assertEquals(newCycle.getMessage(), existingCycle.getMessage());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_configs", Integer.class));
    }

    @Test
    void savingFallbackDoesNotDecryptLaterLinksInTheChain() {
        AiProvider primary = provider("primary");
        AiProvider tailProvider = provider("tail provider");
        AiModelConfig direct = model(primary, "direct fallback");
        AiModelConfig source = model(primary, "source");
        AiModelConfig tail = model(tailProvider, "tail");
        configs.update(direct.getId(), fallbackPatch(tail));
        damageStoredProviderSecrets(tailProvider.getId());

        var saved = configs.update(source.getId(), fallbackPatch(direct));

        assertEquals(direct.getId(), saved.config().getFallbackModelId());
        assertEquals(direct.getName(), saved.fallbackModelName());
        assertEquals(tail.getId(), configs.findById(direct.getId()).getFallbackModelId());
    }

    @Test
    void duplicateManualCapabilityKeepsTheSavedValuesAndErrorMessage() {
        AiModelCapability draft = new AiModelCapability();
        draft.setModelName(" Fixture-Capability ");
        draft.setContextWindowTokens(8192);
        draft.setMaxOutputTokens(2048);
        var saved = configs.createCapability(draft);
        assertEquals("fixture-capability", saved.getModelName());
        assertEquals("manual", saved.getSource());
        assertEquals(1, saved.getSupportsStreaming());
        assertNotNull(saved.getCreateTime());

        var duplicate = new AiModelCapability();
        duplicate.setModelName("FIXTURE-CAPABILITY");
        duplicate.setContextWindowTokens(16384);
        duplicate.setMaxOutputTokens(4096);
        var conflict = assertThrows(IllegalArgumentException.class, () -> configs.createCapability(duplicate));
        assertEquals("模型能力已存在: fixture-capability", conflict.getMessage());
        assertEquals(8192, configs.capabilitiesForModel(null, "fixture-capability").contextWindowTokens());

        var updated = configs.updateCapability("FIXTURE-CAPABILITY", duplicate);
        assertEquals(saved.getCreateTime(), updated.getCreateTime());
        assertEquals(16384, updated.getContextWindowTokens());
        assertEquals(16384, configs.capabilitiesForModel(null, "fixture-capability").contextWindowTokens());
    }

    @Test
    void manualCapabilityUpdateKeepsThePathIdentityAndAnOmittedRemark() {
        var draft = new AiModelCapability();
        draft.setModelName("fixture-capability");
        draft.setContextWindowTokens(8192);
        draft.setMaxOutputTokens(2048);
        draft.setRemark(" 保存说明 ");
        configs.createCapability(draft);

        var patch = new AiModelCapability();
        patch.setModelName("different-name");
        patch.setContextWindowTokens(16384);
        patch.setMaxOutputTokens(0);
        patch.setSupportsStreaming(0);
        var updated = configs.updateCapability(" FIXTURE-CAPABILITY ", patch);

        assertEquals("fixture-capability", updated.getModelName());
        assertEquals("保存说明", updated.getRemark());
        var stored = configs.capabilitiesForModel(null, "fixture-capability");
        assertEquals(16384, stored.contextWindowTokens());
        assertEquals(0, stored.maxOutputTokens());
        assertFalse(stored.supportsStreaming());
        assertFalse(configs.capabilitiesForModel(null, "different-name").recognized());
    }

    @Test
    void probesAreLocalToConnectionAndPreserveUnmeasuredBaselineFlags() {
        AiModelCapability baseline = new AiModelCapability();
        baseline.setModelName("test-model");
        baseline.setContextWindowTokens(65536);
        baseline.setMaxOutputTokens(4096);
        baseline.setSupportsFunctionCalling(1);
        configs.createCapability(baseline);
        AiProvider firstProvider = provider("first-provider");
        AiModelConfig first = model(firstProvider, "first");
        AiModelConfig second = model(provider("second-provider"), "second");
        jdbc.update("UPDATE ai_model_configs SET fallback_model_id=? WHERE id=?", second.getId(), first.getId());
        configs.applyProbeResult(first, Map.of("functionCalling", false));
        assertFalse(configs.capabilitiesForModel(first).supportsFunctionCalling());
        assertTrue(configs.capabilitiesForModel(second).supportsFunctionCalling());
        assertTrue(configs.capabilitiesForModel(null, "test-model").supportsFunctionCalling());
        assertEquals(65536, configs.capabilitiesForModel(first).contextWindowTokens());
        assertNull(jdbc.queryForObject("SELECT supports_streaming FROM ai_model_capability_observations", Integer.class));
        configs.applyProbeResult(first, Map.of("streaming", true));
        configs.applyProbeResult(second, Map.of("structuredOutput", true));
        Map<Integer, AiModelConfigService.CatalogEntry> entries = configs.listCatalog().stream()
                .collect(Collectors.toMap(entry -> entry.config().getId(), entry -> entry));
        assertEquals(second.getName(), entries.get(first.getId()).fallbackModelName());
        ProviderCapabilities firstCapabilities = entries.get(first.getId()).capabilities();
        ProviderCapabilities secondCapabilities = entries.get(second.getId()).capabilities();
        assertEquals(configs.capabilitiesForModel(first), firstCapabilities);
        assertEquals(configs.capabilitiesForModel(second), secondCapabilities);
        assertFalse(firstCapabilities.supportsFunctionCalling());
        assertTrue(firstCapabilities.supportsStreaming());
        assertTrue(secondCapabilities.supportsStructuredOutput());

        AiProvider patch = new AiProvider();
        patch.setApiKey("new-connection-key");
        configs.updateProvider(firstProvider.getId(), patch);
        AiModelConfig refreshed = configs.findById(first.getId());
        assertTrue(configs.capabilitiesForModel(refreshed).supportsFunctionCalling());
        AiModelConfigService.CatalogEntry refreshedEntry = configs.listCatalog().stream()
                .filter(entry -> first.getId().equals(entry.config().getId())).findFirst().orElseThrow();
        assertEquals(configs.capabilitiesForModel(refreshed), refreshedEntry.capabilities());
        configs.applyProbeResult(refreshed, Map.of("streaming", true));
        assertTrue(configs.capabilitiesForModel(refreshed).supportsFunctionCalling());
    }

    @Test
    void availableCatalogPreservesProbeOverridesAndSkipsDisabledConnections() {
        AiProvider enabled = provider("available");
        AiModelConfig accepted = model(enabled, "accepted");
        AiModelConfig noStream = draft(enabled, "no stream");
        noStream.setModel("no-stream-fixture");
        AiModelConfig savedNoStream = configs.create(noStream).config();
        configs.applyProbeResult(savedNoStream, Map.of("streaming", false));

        AiProvider disabled = provider("disabled");
        model(disabled, "disabled");
        AiProvider patch = new AiProvider();
        patch.setEnabled(0);
        configs.updateProvider(disabled.getId(), patch);
        damageStoredProviderSecrets(disabled.getId());

        List<AiModelConfigService.CatalogEntry> available = configs.listAvailableModels();
        assertEquals(List.of(accepted.getId()), available.stream().map(entry -> entry.config().getId()).toList());
        assertEquals(configs.capabilitiesForModel(accepted), available.get(0).capabilities());
    }

    @Test
    void importingAndReactivatingDefaultTouchesOnlyThePreviousOrSelectedModel() {
        AiProvider existing = provider("existing");
        AiModelConfig previous = model(existing, "previous");
        model(existing, "unchanged");
        jdbc.execute("CREATE TABLE activation_writes (model_id INTEGER)");
        jdbc.execute("""
                CREATE TRIGGER count_activation_writes AFTER UPDATE OF is_active ON ai_model_configs
                BEGIN INSERT INTO activation_writes VALUES (NEW.id); END
                """);

        AiProvider batch = new AiProvider();
        batch.setName("batch");
        batch.setBaseUrl("https://example.test/v1");
        batch.setApiKey("fixture-key");
        AiModelConfig ordinary = new AiModelConfig();
        ordinary.setName("first in batch");
        ordinary.setModel("first-fixture");
        AiModelConfig selected = new AiModelConfig();
        selected.setName("default in batch");
        selected.setModel("default-fixture");
        selected.setIsActive(1);
        batch.setModels(List.of(ordinary, selected));

        AiProvider saved = configs.createProvider(batch);
        assertNull(saved.getModels());
        assertEquals(saved.getId(), configs.findById(ordinary.getId()).getProviderId());
        assertEquals(0, configs.findById(ordinary.getId()).getIsActive());
        assertEquals(selected.getId(), configs.getActive().getId());
        assertEquals(List.of(previous.getId()),
                jdbc.queryForList("SELECT model_id FROM activation_writes", Integer.class));

        jdbc.update("DELETE FROM activation_writes");
        assertEquals(selected.getId(), configs.activate(selected.getId()).config().getId());
        assertEquals(List.of(selected.getId()),
                jdbc.queryForList("SELECT model_id FROM activation_writes", Integer.class));
    }

    @Test
    void disablingStreamingClearsRuntimeButDoesNotPreventARecoveryProbe() {
        AiModelConfig model = model(provider("primary"), "first");
        assertNotNull(chat.getDelegate());
        configs.applyProbeResult(model, Map.of("streaming", false));
        assertNull(chat.getDelegate());
        assertDoesNotThrow(() -> context.getBean(DynamicModelProvider.class).buildProbeRuntime(model, false));
        configs.applyProbeResult(model, Map.of("streaming", true));
        assertNotNull(chat.getDelegate());
    }

    @Test
    void schemaIsIdempotentAndRejectsDuplicateDefaults() {
        AiProvider provider = provider("primary");
        AiModelConfig first = model(provider, "first");
        AiModelConfig second = model(provider, "second");
        initializeSchema();
        initializeSchema();
        assertEquals(first.getId(), configs.getActive().getId());
        assertThrows(RuntimeException.class,
                () -> jdbc.update("UPDATE ai_model_configs SET is_active=1 WHERE id=?", second.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_configs WHERE is_active=1", Integer.class));
    }

    @Test
    void catalogRefreshUpdatesSystemLimitsAndPreservesManualOverrides() {
        jdbc.update("UPDATE ai_model_capabilities SET context_window_tokens=1 WHERE model_name='deepseek-flash'");
        AiModelCapability manual = configs.listModelCapabilities().stream()
                .filter(row -> row.getModelName().equals("mimo-v2.6-pro")).findFirst().orElseThrow();
        manual.setContextWindowTokens(65_536);
        configs.updateCapability(manual.getModelName(), manual);
        initializeSchema();
        assertEquals(1_000_000, configs.capabilitiesForModel(null, "deepseek-flash").contextWindowTokens());
        assertEquals(65_536, configs.capabilitiesForModel(null, "mimo-v2.6-pro").contextWindowTokens());
        assertEquals("manual", configs.capabilitiesForModel(null, "mimo-v2.6-pro").source());
        assertFalse(configs.capabilitiesForModel(null, "gpt5.5").recognized());
    }

    @Test
    void capabilityNamesUseTheSameOrderAsTheFullCatalog() {
        List<String> names = configs.listCapabilityModelNames();

        assertFalse(names.isEmpty());
        assertEquals(configs.listModelCapabilities().stream().map(AiModelCapability::getModelName).toList(), names);
    }

    private void initializeSchema() {
        new ResourceDatabasePopulator(new ClassPathResource("sql/schema.sql")).execute(dataSource);
    }

    @Test
    void previewUsesTheSavedConnectionWithoutWritesOrCredentialDisclosure() {
        AiProvider provider = provider("preview-provider");
        AiModelConfig draft = draft(provider, "Preview");
        draft.setModel("mimo-v2.6-pro");
        draft.setApiKey("forged-secret");
        draft.setHeadersJson("{\"Authorization\":\"forged-header\"}");
        draft.setBaseUrl("https://forged.test/v1");
        draft.setProtocol("responses");
        draft.setTemperature(0.7);

        ModelRequestPlan.Preview preview = configs.previewRequest(draft);
        assertTrue(preview.valid());
        assertEquals("chat_completions", preview.protocol());
        assertFalse(preview.requestParameters().containsKey("temperature"));
        String json = com.alibaba.fastjson.JSON.toJSONString(preview);
        assertFalse(json.contains("test-key"));
        assertFalse(json.contains("forged-"));
        assertFalse(json.contains("Authorization"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_configs", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_providers", Integer.class));
        assertNull(chat.getDelegate());
        assertEquals("test-key", configs.findProviderById(provider.getId()).getApiKey());
        assertEquals("forged-secret", draft.getApiKey());
    }

    @Test
    void invalidImportRollsBackProviderAndDefaultAndTemperatureCanBeCleared() {
        AiProvider first = provider("primary");
        AiModelConfig active = model(first, "active");
        Object delegate = chat.getDelegate();
        AiProvider invalid = new AiProvider();
        invalid.setName("Invalid import");
        invalid.setProviderKey("mimo");
        invalid.setBaseUrl("https://example.test/v1");
        invalid.setApiKey("test-key");
        invalid.setProtocol("chat_completions");
        AiModelConfig imported = new AiModelConfig();
        imported.setName("Bad parameters");
        imported.setModel("mimo-v2.6-pro");
        imported.setTemperature(2.0);
        imported.setIsActive(1);
        invalid.setModels(java.util.List.of(imported));

        assertThrows(ModelRequestPlan.ValidationException.class, () -> configs.createProvider(invalid));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_providers", Integer.class));
        assertEquals(active.getId(), configs.getActive().getId());
        assertSame(delegate, chat.getDelegate());

        AiModelConfig patch = draft(first, "active");
        patch.setTemperature(0.7);
        configs.update(active.getId(), patch);
        assertEquals(0.7, configs.findById(active.getId()).getTemperature());
        patch.setTemperature(null);
        configs.update(active.getId(), patch);
        assertNull(configs.findById(active.getId()).getTemperature());
        patch.setThinkingEnabled(2);
        assertThrows(ModelRequestPlan.ValidationException.class, () -> configs.update(active.getId(), patch));
        assertNull(configs.findById(active.getId()).getThinkingEnabled());
    }

    @Test
    void connectionChangesValidateExistingModelsBeforeCommitting() {
        AiProvider provider = provider("Responses");
        AiProvider connection = new AiProvider();
        connection.setProtocol("responses");
        connection.setCompletionsPath("/responses");
        provider = configs.updateProvider(provider.getId(), connection);
        AiModelConfig model = draft(provider, "GPT");
        model.setModel("gpt-6.1-sol");
        AiModelConfig active = configs.create(model).config();
        Object delegate = chat.getDelegate();
        AiProvider invalidConnection = new AiProvider();
        invalidConnection.setProtocol("chat_completions");
        invalidConnection.setCompletionsPath("/chat/completions");
        Integer providerId = provider.getId();

        assertThrows(ModelRequestPlan.ValidationException.class, () -> configs.updateProvider(providerId, invalidConnection));
        assertEquals("responses", configs.findProviderById(providerId).getProtocol());
        assertEquals("responses", configs.findById(active.getId()).getProtocol());
        assertSame(delegate, chat.getDelegate());
    }

    @Test
    void refreshedCatalogCoversCurrentChatModelsAndDropsRetiredMimoSystemRows() {
        Set<String> expected = Set.of(
                "gpt-6-astra", "gpt-6.1-sol", "gpt-6.1-terra", "gpt-6-luna",
                "deepseek-flash", "deepseek-v4-pro",
                "kimi-k3.1-pro", "kimi-k3.1-pro-highspeed", "kimi-k3", "kimi-k2.7-code", "kimi-k2.7-code-highspeed", "kimi-k2.6",
                "qwen3.8-max", "qwen3.8-flash", "qwen3.7-plus",
                "glm-5.3", "glm-5.3-flash", "glm-5.3-flashx", "glm-5.3-flashx-legal",
                "gemini-4-argon", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite",
                "mimo-v2.6-pro", "mimo-v2.6-flash", "mimo-v2.6-pro-ultraspeed");
        jdbc.update("INSERT INTO ai_model_capabilities(model_name,source,context_window_tokens,max_output_tokens) VALUES('mimo-v2.5','system',1000000,128000)");
        initializeSchema();
        assertEquals(expected, configs.listModelCapabilities().stream()
                .map(AiModelCapability::getModelName).collect(Collectors.toSet()));
        for (String name : expected) {
            var caps = configs.capabilitiesForModel(null, name);
            assertTrue(caps.recognized(), name);
            assertTrue(caps.supportsStreaming(), name);
            assertTrue(caps.supportsFunctionCalling(), name);
            assertTrue(caps.maxOutputTokens() > 0, name);
        }
        assertFalse(configs.capabilitiesForModel(null, "mimo-v2.5").recognized());
        assertFalse(configs.capabilitiesForModel(null, "mimo-v2.5-pro").recognized());
        assertEquals(1_050_000, configs.capabilitiesForModel("openai", "gpt-6.1-sol").contextWindowTokens());
        assertEquals(65_536, configs.capabilitiesForModel("gemini", "gemini-4-argon").maxOutputTokens());
    }

    @Test
    void kimiCatalogResolvesBothProviderPrefixesAndCreatesAnActiveModel() {
        Map<String, Integer> windows = Map.of(
                "kimi-k3.1-pro", 1_048_576, "kimi-k3.1-pro-highspeed", 1_048_576, "kimi-k3", 1_048_576,
                "kimi-k2.7-code", 262_144, "kimi-k2.7-code-highspeed", 262_144, "kimi-k2.6", 262_144);
        windows.forEach((model, window) -> {
            var caps = configs.capabilitiesForModel("kimi", model);
            assertTrue(caps.recognized(), model);
            assertTrue(caps.supportsReasoning(), model);
            assertTrue(caps.supportsStreaming(), model);
            assertTrue(caps.supportsFunctionCalling(), model);
            assertEquals(window.intValue(), caps.contextWindowTokens(), model);
            assertEquals(model.startsWith("kimi-k3") ? 1_048_576 : 32_768, caps.maxOutputTokens(), model);
            assertEquals(caps, configs.capabilitiesForModel("custom", "kimi/" + model));
            assertEquals(caps, configs.capabilitiesForModel("custom", "moonshot/" + model));
        });
        AiProvider provider = new AiProvider();
        provider.setName("Kimi");
        provider.setProviderKey("kimi");
        provider.setBaseUrl("https://api.moonshot.cn/v1");
        provider.setApiKey("test-key");
        provider.setProtocol("chat_completions");
        provider.setCompletionsPath("/chat/completions");
        provider = configs.createProvider(provider);
        AiModelConfig draft = draft(provider, "Kimi K3.1 Pro");
        draft.setModel("kimi-k3.1-pro");
        AiModelConfig saved = configs.create(draft).config();

        assertEquals(saved.getId(), configs.getActive().getId());
        assertEquals("kimi", saved.getProviderKey());
        assertEquals("https://api.moonshot.cn/v1", saved.getBaseUrl());
        assertNotNull(chat.getDelegate());
    }

    private void damageStoredProviderSecrets(int providerId) {
        jdbc.update("UPDATE ai_providers SET api_key=?, headers_json=? WHERE id=?", DAMAGED_SECRET, DAMAGED_SECRET, providerId);
    }

    private AiProvider provider(String name) {
        AiProvider provider = new AiProvider();
        provider.setName(name);
        provider.setProviderKey("custom");
        provider.setBaseUrl("https://example.test/v1");
        provider.setApiKey("test-key");
        provider.setProtocol("chat_completions");
        return configs.createProvider(provider);
    }

    private AiModelConfig model(AiProvider provider, String name) {
        return configs.create(draft(provider, name)).config();
    }

    private AiModelConfig draft(AiProvider provider, String name) {
        AiModelConfig model = new AiModelConfig();
        model.setProviderId(provider.getId());
        model.setName(name);
        model.setModel("test-model");
        return model;
    }

    private static AiModelConfig fallbackPatch(AiModelConfig fallback) {
        var patch = new AiModelConfig();
        patch.setFallbackModelId(fallback.getId());
        return patch;
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TxConfig {}
}
