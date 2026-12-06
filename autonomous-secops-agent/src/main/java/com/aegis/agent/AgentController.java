package com.aegis.agent;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "AI agent", description = "Run and inspect the SecOps audit (role OFFICER)")
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final SecOpsAuditService auditService;

    /** Runs an audit now instead of waiting for the next scheduled one. */
    @Operation(summary = "Run an AI audit now",
            description = "Role: OFFICER. The agent lists the MCP tools and lets the local model (qwen3:8b) choose "
                    + "which to call; guardrails accept only proposals backed by this audit's surveillance results. "
                    + "Falls back to fixed rules if the model is unavailable. Takes about 10-60 s.")
    @PostMapping("/audit")
    public SecOpsAuditService.AuditReport triggerAudit() {
        return auditService.runAudit("manual");
    }

    @Operation(summary = "Last audit report",
            description = "Role: OFFICER. Mode (LLM_AGENT or RULES), the tool calls the model chose, proposals "
                    + "filed or blocked, and the model's summary. 204 before the first audit.")
    @GetMapping("/status")
    public ResponseEntity<SecOpsAuditService.AuditReport> lastAudit() {
        SecOpsAuditService.AuditReport report = auditService.getLastReport();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }
}
