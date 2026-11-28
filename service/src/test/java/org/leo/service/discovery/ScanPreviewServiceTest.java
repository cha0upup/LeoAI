package org.leo.service.discovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.leo.service.discovery.NetworkDiscoveryDtos.PortPolicy;
import org.leo.service.discovery.NetworkDiscoveryDtos.PreviewResponse;
import org.leo.service.discovery.NetworkDiscoveryDtos.ScanConfig;
import org.leo.service.discovery.NetworkDiscoveryDtos.TargetInput;
import org.leo.service.discovery.NetworkDiscoveryDtos.ExecutionConfig;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanPreviewServiceTest {

    private final ScanPlanService planner = new ScanPlanService(new TargetResolver(), new PortPolicyResolver(),
            new NetworkProbeAnalysisService(new org.leo.service.fingerprint.FingerprintManageService()));
    private final ScanPreviewService service = new ScanPreviewService(planner);

    @ParameterizedTest
    @CsvSource({"19, 1, 950 B", "20, 3, 1000 B", "21, 3, 1 KB"})
    void preservesProbeRoundingAndResultSizeUnits(int combinations, int probes, String size) {
        var response = service.preview(new ScanConfig("estimates", new TargetInput(List.of("127.0.0.1"), List.of()),
                new PortPolicy("custom", List.of("1-" + combinations), List.of(), List.of()),
                null, null, List.of("PORT_SCAN", "SERVICE_PROBE")));
        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(probes, response.preview().serviceProbeCount());
        assertEquals(size, response.preview().estimatedSize());
        assertEquals(0L, response.preview().fingerprintProbeUpperBound());
    }

    @Test
    void resolvesPortPoliciesWithoutSharingMutablePresets() {
        var resolver = new PortPolicyResolver();
        assertEquals(resolver.resolve(new PortPolicy("quick", null, null, null)), resolver.resolve(null));
        assertEquals(resolver.resolve(new PortPolicy("standard", null, null, null)),
                resolver.resolve(new PortPolicy(null, null, null, null)));
        for (String profile : List.of("quick", "standard", "extended")) {
            var policy = new PortPolicy(profile, null, null, null);
            var ports = resolver.resolve(policy);
            var snapshot = List.copyOf(ports);
            ports.clear();
            assertEquals(snapshot, resolver.resolve(policy));
        }
        assertEquals(List.of(1, 3, 65535), resolver.resolve(new PortPolicy(
                "custom", List.of(" 1-3 "), List.of(3, 65535, 0, 65536), List.of(2))));
    }

    @Test
    void doesNotMultiplyExplicitPortsByThePortPolicy() {
        ScanConfig scan = new ScanConfig(
                "explicit ports",
                new TargetInput(List.of("127.0.0.1:80", "127.0.0.2:443"), List.of()),
                new PortPolicy("custom", List.of(), List.of(80, 443, 8080), List.of()),
                null, null, List.of("REACHABILITY", "PORT_SCAN", "SERVICE_PROBE"));

        PreviewResponse response = service.preview(scan);

        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(2, response.preview().hostCount());
        assertEquals(2, response.preview().portCount());
        assertEquals(2, response.preview().combinationCount());
        assertEquals(2, response.preview().reachabilityProbeCount());
    }

    @Test
    void boundsDiscoveryIndependentlyOfTheSelectedPortScanPolicy() {
        List<Integer> ports = new java.util.ArrayList<>();
        for (int port = 1; port <= 26; port++) ports.add(port);

        PreviewResponse response = service.preview(new ScanConfig(
                "large reachability",
                new TargetInput(List.of("192.0.0.0/20"), List.of()),
                new PortPolicy("custom", List.of(), ports, List.of()),
                null, null, List.of("REACHABILITY", "PORT_SCAN", "SERVICE_PROBE")));

        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(4096 * 9, response.preview().reachabilityProbeCount());
    }

    @Test
    void mixedTargetsReserveExplicitPortsRegardlessOfInputOrder() {
        PortPolicy policy = new PortPolicy("custom", List.of("1-100"), List.of(), List.of());
        var first = planner.plan(new ScanConfig("mixed", new TargetInput(
                List.of("127.0.0.1", "127.0.0.1:45678"), List.of()), policy, null, null, List.of("REACHABILITY", "PORT_SCAN", "SERVICE_PROBE")));
        ScanConfig reversed = new ScanConfig("mixed", new TargetInput(
                List.of("127.0.0.1:45678", "127.0.0.1"), List.of()), policy, null, null, List.of("REACHABILITY", "PORT_SCAN", "SERVICE_PROBE"));
        var second = planner.plan(reversed);

        assertEquals(Set.copyOf(first.reachabilityTargets()), Set.copyOf(second.reachabilityTargets()));
        assertEquals(1, first.reachabilityTargets().size());
        assertEquals(45678, first.reachabilityTargets().get(0).get("port"));
        assertEquals(true, first.reachabilityTargets().get(0).get("explicitPort"));
        assertEquals(101, first.targets().size());
        assertEquals(first.targets().size(), service.preview(reversed).preview().combinationCount());
        assertEquals(first.reachabilityTargets().size(), service.preview(reversed).preview().reachabilityProbeCount());
    }

    @Test
    void deduplicatesEndpointsWithoutLosingTheExplicitUrl() {
        var plan = planner.plan(new ScanConfig("url", new TargetInput(
                List.of("127.0.0.1", "http://127.0.0.1:8080/app"), List.of()),
                new PortPolicy("custom", List.of(), List.of(8080, 9090), List.of()), null, null, List.of("REACHABILITY", "PORT_SCAN", "SERVICE_PROBE")));

        assertEquals(2, plan.targets().size());
        assertEquals("http://127.0.0.1:8080/app", plan.targets().get(0).get("baseUrl"));
        assertEquals(List.of(Map.of("hostname", "127.0.0.1"), Map.of("baseUrl", "http://127.0.0.1:8080/app")), plan.targets().get(0).get("applications"));
        assertEquals(List.of(Map.of("hostname", "127.0.0.1")), plan.targets().get(1).get("applications"));
        assertThrows(UnsupportedOperationException.class, () -> plan.targets().get(0).put("port", 80));
        assertThrows(UnsupportedOperationException.class, () -> plan.targets().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.reachabilityTargets().get(0).clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.hosts().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.ports().clear());
        List<?> applications = (List<?>) plan.targets().get(0).get("applications");
        assertThrows(UnsupportedOperationException.class, applications::clear);
        assertThrows(UnsupportedOperationException.class, () -> ((Map<?, ?>) applications.get(0)).clear());
    }

    @Test
    void snapshotsRulesBeforeTheyCanBeChangedWhileWaitingForExecution() {
        var analysis = org.mockito.Mockito.mock(NetworkProbeAnalysisService.class);
        Map<String, Object> request = new java.util.LinkedHashMap<>(Map.of("method", "GET"));
        request.put("optional", null);
        List<Map<String, Object>> requests = new java.util.ArrayList<>(List.of(request));
        Map<String, Object> rule = new java.util.LinkedHashMap<>(Map.of("id", "test-rule", "requests", requests));
        org.mockito.Mockito.when(analysis.snapshotRules(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(rule));
        var snapshotPlanner = new ScanPlanService(new TargetResolver(), new PortPolicyResolver(), analysis);
        var plan = snapshotPlanner.plan(new ScanConfig("rules", new TargetInput(List.of("127.0.0.1:80"), List.of()),
                null, null, null, List.of("PORT_SCAN", "SERVICE_PROBE", "FINGERPRINT")));

        request.put("method", "POST");
        requests.clear();
        rule.put("id", "changed");

        assertEquals("test-rule", plan.fingerprintRules().get(0).get("id"));
        List<?> snapshot = (List<?>) plan.fingerprintRules().get(0).get("requests");
        assertEquals("GET", ((Map<?, ?>) snapshot.get(0)).get("method"));
        assertTrue(((Map<?, ?>) snapshot.get(0)).containsKey("optional"));
        assertNull(((Map<?, ?>) snapshot.get(0)).get("optional"));
        assertThrows(UnsupportedOperationException.class, () -> ((Map<?, ?>) snapshot.get(0)).clear());
    }

    @Test
    void previewAndExecutionRejectTheSameInvalidConfiguration() {
        ScanConfig invalid = new ScanConfig("invalid", new TargetInput(List.of("127.0.0.1"), List.of()),
                null, new ExecutionConfig(257, 1000), null, List.of("PORT_SCAN"));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> planner.plan(invalid));
        assertEquals(List.of(failure.getMessage()), service.preview(invalid).errors());
        assertNull(service.preview(null).preview());
    }

    @Test
    void previewAndExecutionRejectOversizedPortPlansEvenBeforeDeduplication() {
        var scan = new ScanConfig("large plan", new TargetInput(List.of(
                "192.0.2.0/30", "http://192.0.2.1/a", "http://192.0.2.1/b", "http://192.0.2.1/c",
                "http://192.0.2.1/d", "http://192.0.2.1/e"), List.of()),
                new PortPolicy("custom", List.of("1-65535"), List.of(), List.of()),
                null, null, List.of("PORT_SCAN"));

        assertPlanLimitInPreviewAndExecution(scan);
    }

    @Test
    void combinedPortAndReachabilityPlanSharesTheSameLimit() {
        var scan = new ScanConfig("combined plan", new TargetInput(List.of("192.0.2.0/30"), List.of()),
                new PortPolicy("custom", List.of("1-65535"), List.of(), List.of()),
                null, null, List.of("REACHABILITY", "PORT_SCAN"));

        assertPlanLimitInPreviewAndExecution(scan);
    }

    private void assertPlanLimitInPreviewAndExecution(ScanConfig scan) {
        var error = assertThrows(IllegalArgumentException.class, () -> planner.plan(scan));
        assertTrue(error.getMessage().contains("计划行数超过上限"));
        var preview = service.preview(scan);
        assertNull(preview.preview());
        assertEquals(List.of(error.getMessage()), preview.errors());
    }

    @Test
    void reachabilityOnlyIgnoresPortPolicyAndDoesNotExpandPortScanTargets() {
        ScanConfig scan = new ScanConfig("alive", new TargetInput(List.of("192.0.2.0/24"), List.of()),
                new PortPolicy("custom", List.of("1-65535"), List.of(), List.of()),
                null, null, List.of("REACHABILITY"));
        var plan = planner.plan(scan);
        var preview = service.preview(scan).preview();
        assertTrue(plan.targets().isEmpty());
        assertTrue(plan.ports().isEmpty());
        assertEquals(plan.hosts().size() * NetworkProbeLimits.DEFAULT_REACHABILITY_PORTS.size(), plan.reachabilityTargets().size());
        assertEquals(0, preview.combinationCount());
        assertEquals(0, preview.serviceProbeCount());
        assertEquals("25 KB", preview.estimatedSize());
        assertEquals(List.of("REACHABILITY"), plan.stages().stream().map(Enum::name).toList());
    }

    @Test
    void preservesHostOrderAndExplicitPortPrecedenceWithAndWithoutDiscovery() {
        var input = new TargetInput(List.of("198.18.0.2", "198.18.0.1:18080", "198.18.0.2:80",
                "198.18.0.1:18080", "198.18.0.3"), List.of());
        var policy = new PortPolicy("custom", List.of(), List.of(8080), List.of());
        var portsOnly = planner.plan(new ScanConfig("ports", input, policy,
                null, null, List.of("PORT_SCAN")));
        var discovery = planner.plan(new ScanConfig("discovery", input, policy,
                null, null, List.of("REACHABILITY", "PORT_SCAN")));

        assertEquals(List.of("198.18.0.2", "198.18.0.1", "198.18.0.3"), portsOnly.hosts());
        assertEquals(portsOnly.hosts(), discovery.hosts());
        assertEquals(portsOnly.targets(), discovery.targets());
        assertEquals(4, portsOnly.targets().size());
        assertTrue(portsOnly.reachabilityTargets().isEmpty());
        var probes = discovery.reachabilityTargets();
        assertEquals(2 + NetworkProbeLimits.DEFAULT_REACHABILITY_PORTS.size(), probes.size());
        assertEquals(Map.of("host", "198.18.0.2", "port", 80, "protocol", "tcp", "explicitPort", true), probes.get(0));
        assertEquals(Map.of("host", "198.18.0.1", "port", 18080, "protocol", "tcp", "explicitPort", true), probes.get(1));
        assertTrue(probes.subList(2, probes.size()).stream().allMatch(probe ->
                "198.18.0.3".equals(probe.get("host")) && Boolean.FALSE.equals(probe.get("explicitPort"))));
    }

    @Test
    void skippingDiscoveryAcceptsLargePortWorkWithinTheLimit() {
        List<String> endpoints = java.util.stream.IntStream.rangeClosed(1, 40)
                .mapToObj(port -> "127.0.0.1:" + port).toList();
        ScanConfig scan = new ScanConfig("ports", new TargetInput(endpoints, List.of()),
                null, null, null, List.of("PORT_SCAN"));
        var plan = planner.plan(scan);
        var preview = service.preview(scan).preview();
        assertEquals(40, plan.targets().size());
        assertTrue(plan.reachabilityTargets().isEmpty());
        assertEquals(0, preview.reachabilityProbeCount());
        assertEquals(0, preview.serviceProbeCount());
        ScanConfig oversized = new ScanConfig("large ports", new TargetInput(List.of("192.0.2.0/30"), List.of()),
                new PortPolicy("custom", List.of("1-65535"), List.of(), List.of()),
                null, null, List.of("PORT_SCAN"));
        var large = service.preview(oversized);
        assertTrue(large.errors().isEmpty(), large.errors().toString());
        assertEquals(4 * 65535, large.preview().combinationCount());
        assertTrue(large.preview().warnings().stream().anyMatch(warning -> warning.contains("组合数较大")));
    }

    @Test
    void advisoryThresholdsStillWarnBelowTheHardLimit() {
        var scan = new ScanConfig("large hosts", new TargetInput(List.of("198.18.0.0/18"), List.of()),
                new PortPolicy("custom", List.of(), List.of(80), List.of()),
                null, null, List.of("REACHABILITY", "PORT_SCAN"));
        var response = service.preview(scan);
        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(16384, response.preview().hostCount());
        assertEquals(16384, response.preview().combinationCount());
        assertEquals(16384 * 9, response.preview().reachabilityProbeCount());
        assertTrue(response.preview().warnings().stream().anyMatch(warning ->
                warning.contains("10000") && warning.contains("仅提示")));
        var execution = planner.plan(scan);
        assertEquals(16384, execution.hosts().size());
        assertEquals(16384 * 8, execution.reachabilityTargets().size());
    }

    @Test
    void largeRawInputAndExclusionListsAreWarnedAboutButFullyApplied() {
        List<String> items = java.util.stream.IntStream.range(0, 400)
                .mapToObj(index -> "198.18." + (index / 256) + "." + (index % 256)).toList();
        var response = service.preview(new ScanConfig("bulk", new TargetInput(items, items.subList(0, 200)),
                new PortPolicy("custom", List.of(), List.of(80), List.of()),
                null, null, List.of("PORT_SCAN")));
        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(400, response.preview().originalCount());
        assertEquals(200, response.preview().hostCount());
        assertTrue(response.preview().warnings().stream().anyMatch(warning -> warning.contains("输入目标条目较多")));
        assertTrue(response.preview().warnings().stream().anyMatch(warning -> warning.contains("排除条目较多")));
    }

    @Test
    void largeFingerprintRequestEstimateIsOnlyAWarning() {
        var analysis = org.mockito.Mockito.mock(NetworkProbeAnalysisService.class);
        var requests = java.util.Collections.nCopies(16, Map.of("path", "/"));
        var rules = java.util.stream.IntStream.range(0, 64).mapToObj(index -> Map.<String, Object>of(
                "fingerprintId", "rule-" + index, "rule", Map.of("requests", requests))).toList();
        org.mockito.Mockito.when(analysis.snapshotRules(org.mockito.ArgumentMatchers.any())).thenReturn(rules);
        var preview = new ScanPreviewService(new ScanPlanService(new TargetResolver(), new PortPolicyResolver(), analysis));
        var response = preview.preview(new ScanConfig("components", new TargetInput(List.of("198.18.0.0/26"), List.of()),
                new PortPolicy("custom", List.of(), List.of(80), List.of()), null, null,
                List.of("PORT_SCAN", "SERVICE_PROBE", "FINGERPRINT")));
        assertTrue(response.errors().isEmpty(), response.errors().toString());
        assertEquals(65536L, response.preview().fingerprintProbeUpperBound());
        assertTrue(response.preview().warnings().stream().anyMatch(warning -> warning.contains("组件请求上界较大")));
        assertTrue(response.preview().warnings().stream().noneMatch(warning -> warning.contains("将失败") || warning.contains("单次最多")));
    }

    @Test
    void requiresExplicitValidStageSelections() {
        ScanConfig missingStages = new ScanConfig(null, new TargetInput(List.of("127.0.0.1:80"), null),
                null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> planner.plan(missingStages));
        for (List<String> stages : List.of(List.<String>of(), List.of("SERVICE_PROBE"), List.of("PORT_SCAN", "FINGERPRINT"), List.of("UNKNOWN"))) {
            ScanConfig invalid = new ScanConfig("invalid", missingStages.targets(), null, null, null, stages);
            var failure = assertThrows(IllegalArgumentException.class, () -> planner.plan(invalid));
            assertEquals(List.of(failure.getMessage()), service.preview(invalid).errors());
        }
        ScanConfig onlyAlive = new ScanConfig(null, missingStages.targets(), null, null, null, List.of("REACHABILITY"));
        assertEquals(List.of("REACHABILITY"), planner.plan(onlyAlive).stages().stream().map(Enum::name).toList());
    }

}
