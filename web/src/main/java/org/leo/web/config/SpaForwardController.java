package org.leo.web.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 将页面导航转发到 index.html，由前端 Vue Router 处理。
 */
@Controller
public class SpaForwardController {
    private static final String PAGE_SEGMENT = "[^.]+";

    // 首段排除 API 与静态资源目录，避免页面回退掩盖接口或资源错误。
    private static final String PAGE_ROOT = "/{path:(?!(?:platform|agent-node|assets)$)" + PAGE_SEGMENT + "}";
    private static final String PAGE_CHILD = PAGE_ROOT + "/{sub:" + PAGE_SEGMENT + "}";

    @GetMapping({
            PAGE_ROOT,
            PAGE_CHILD,
            PAGE_CHILD + "/{rest:" + PAGE_SEGMENT + "}"
    })
    public String forward() {
        return "forward:/index.html";
    }
}
