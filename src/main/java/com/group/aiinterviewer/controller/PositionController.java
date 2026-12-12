package com.group.aiinterviewer.controller;

import com.group.aiinterviewer.service.PositionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 岗位列表接口。
 *
 * <p>解决的问题：前端首页要让用户选"我面哪个岗位"，所以需要一个接口返回可选岗位。
 * 控制器写得极薄（只转发给 service），这样"数据从哪来"和"怎么暴露出去"两件事彻底分开，
 * 零基础同学也容易讲清楚：Controller 管路由，Service 管数据。</p>
 */
@RestController
public class PositionController {

    private final PositionService positionService;

    /**
     * @param positionService 岗位数据服务
     */
    public PositionController(PositionService positionService) {
        this.positionService = positionService;
    }

    /**
     * 取全部岗位。
     *
     * <p>成功响应直接是业务对象（不包 code/message/data 外壳），这是接口契约的硬要求。</p>
     *
     * @return {"positions":[{...},{...}]}
     */
    @GetMapping("/api/positions")
    public PositionService.PositionList positions() {
        return positionService.listAll();
    }
}
