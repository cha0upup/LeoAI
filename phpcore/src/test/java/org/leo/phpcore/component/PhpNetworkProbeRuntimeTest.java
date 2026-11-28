package org.leo.phpcore.component;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.leo.phpcore.PhpTestSupport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PhpNetworkProbeRuntimeTest {
    @Test
    void cgiRejectsProbeStartBeforeCreatingState(@TempDir Path temp) throws Exception {
        assumeTrue(PhpTestSupport.commandSucceeds("php-cgi", "-v"), "php-cgi is not installed");
        Path component = Path.of(getClass().getResource("/components/NetworkProbeComponent.php").toURI());
        Path script = temp.resolve("probe-runtime.php");
        Files.writeString(script, """
                <?php
                $component = require %s;
                $handle = $component['handle'];
                echo json_encode([
                    'start' => $handle('startTask', ['plan' => ['targets' => []]]),
                    'query' => $handle('queryTask', ['taskId' => 'none0000']),
                    'stateCreated' => is_dir($base)
                ]);
                """.formatted(PhpTestSupport.phpString(component.toString())));

        var result = PhpTestSupport.runJson(5, "php-cgi", "-q", "-d", "sys_temp_dir=" + temp,
                "-f", script.toString());
        Map<?, ?> start = assertInstanceOf(Map.class, result.get("start"));
        assertEquals(501, start.get("code"));
        assertTrue(start.get("msg").toString().contains("cgi-fcgi"));
        assertFalse(start.containsKey("taskId"));
        assertEquals(404, assertInstanceOf(Map.class, result.get("query")).get("code"));
        assertEquals(false, result.get("stateCreated"));
    }
}
