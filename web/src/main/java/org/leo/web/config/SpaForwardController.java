package org.leo.web.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * 将页面导航转发到 index.html，由前端 Vue Router 处理。
 */
@Controller
public class SpaForwardController {
    // 首段排除 API 与静态资源目录，避免页面回退掩盖接口或资源错误。
    private static final String PAGE_ROOT = "/{path:(?!(?:platform|agent-node|assets)$)[^.]+}";
    private static final String PAGE_CHILD = PAGE_ROOT + "/{sub:[^.]+}";

    @RequestMapping(method = RequestMethod.GET, value = {
            PAGE_ROOT,
            PAGE_CHILD,
            PAGE_CHILD + "/{rest:[^.]+}"
    })
    public String forward() {
        return "forward:/index.html";
    }
}
