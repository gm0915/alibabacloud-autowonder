package com.aliyun.autowonder.runtimeinstance;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Public, credential-free installer scripts; enrollment itself requires a registration ticket. */
@RestController
@RequestMapping("/api/daemon/runtime-bootstrap")
public class RuntimeBootstrapController {
    @org.springframework.beans.factory.annotation.Autowired private RuntimeClientMaintenanceService maintenance;
    @GetMapping(value="/maintenance/{os}",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> maintenance(@PathVariable String os) {
        return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").body(maintenance.script(os));
    }
    private final RuntimeBootstrapService bootstrap;
    public RuntimeBootstrapController(RuntimeBootstrapService bootstrap){this.bootstrap=bootstrap;}
    @GetMapping(value="/{os}",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> script(@PathVariable String os){
        return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").body(bootstrap.script(os));
    }
}
