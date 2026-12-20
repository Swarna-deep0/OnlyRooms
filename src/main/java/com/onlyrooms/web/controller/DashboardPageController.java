package com.onlyrooms.web.controller;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public entry pages for the landlord application. The shell contains no
 * account data; landlord and administrator APIs retain their own role checks.
 * Explicit aliases prevent an HTML fallback from swallowing unknown API paths.
 */
@RestController
@RequestMapping({
        "/dashboard",
        "/dashboard/",
        "/dashboard/summary",
        "/dashboard/terms",
        "/dashboard/sign-in",
        "/dashboard/register",
        "/dashboard/profile",
        "/dashboard/properties",
        "/dashboard/properties/new"
})
public class DashboardPageController {

    @GetMapping(produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> dashboard() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(new ClassPathResource("static/landlord.html"));
    }

    @RequestMapping(method = RequestMethod.HEAD, produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Void> dashboardHeaders() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .build();
    }
}
