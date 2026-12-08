package com.routeforge.web.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class PlannerPageController {
    @GetMapping({"/", "/planner"})
    public String planner() {
        return "planner";
    }

    @GetMapping("/dispatch")
    public String dispatch() {
        return "dispatch";
    }
}
