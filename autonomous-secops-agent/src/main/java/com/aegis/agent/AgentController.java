package com.aegis.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final SecOpsAuditService auditService;

    /** Runs an audit now instead of waiting for the next scheduled one. */
    @PostMapping("/audit")
    public SecOpsAuditService.AuditReport triggerAudit() {
        return auditService.runAudit("manual");
    }

    @GetMapping("/status")
    public ResponseEntity<SecOpsAuditService.AuditReport> lastAudit() {
        SecOpsAuditService.AuditReport report = auditService.getLastReport();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }
}
