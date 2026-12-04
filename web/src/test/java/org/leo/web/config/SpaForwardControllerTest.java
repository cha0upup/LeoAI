package org.leo.web.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SpaForwardControllerTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new SpaForwardController(), new FixtureApi())
            .addFilters(new StaticResourceCacheFilter())
            .build();

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/admin", "/main/settings", "/main/agent/demo", "/platform-guide"})
    void forwardsPageNavigationsToTheSpa(String path) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/platform", "/platform/demo", "/agent-node/demo/status", "/assets/missing",
            "/missing.js", "/main/settings.json/extra", "/main/agent/demo.json", "/main/agent/demo/extra"})
    void leavesApiAssetAndUnmatchedPathsOutsideThePageFallback(String path) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().isNotFound())
                .andExpect(forwardedUrl(null));
    }

    @Test
    void preservesTheGetMappingBehaviorForHeadAndPost() throws Exception {
        mvc.perform(head("/login"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate"));
        mvc.perform(post("/login"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(forwardedUrl(null))
                .andExpect(header().doesNotExist(HttpHeaders.CACHE_CONTROL));
    }

    @Test
    void preservesMethodErrorsForKnownApiPaths() throws Exception {
        mvc.perform(get("/platform/demo/update"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(forwardedUrl(null));
        mvc.perform(post("/platform/demo/update"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl(null));
    }

    @RestController
    static class FixtureApi {
        @PostMapping("/platform/demo/update")
        void update() {
        }
    }
}
